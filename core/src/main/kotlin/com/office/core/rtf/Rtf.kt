package com.office.core.rtf

import com.office.core.docx.DocxTable
import com.office.core.text.Alignment
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import java.nio.charset.Charset

/**
 * Rich Text Format, as written by Word, WordPad, TextEdit and LibreOffice: paragraphs, bold, italic, underline,
 * strike, sizes, colours, alignment, headings, lists and simple tables. Pictures, fields' codes, headers and other
 * destinations are skipped; the document is then marked as a lossy import.
 */
object Rtf {
    const val MIME = "application/rtf"

    fun isRtf(bytes: ByteArray): Boolean {
        var i = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) i = 3
        while (i < bytes.size && bytes[i].toInt().toChar().isWhitespace()) i++
        return String(bytes, i, minOf(5, bytes.size - i), Charsets.ISO_8859_1) == "{\\rtf"
    }

    fun read(bytes: ByteArray): TextDocument = RtfParser(bytes).parse()

    fun write(doc: TextDocument): ByteArray = RtfWriter.write(doc).toByteArray(Charsets.US_ASCII)
}

private class CharProps(
    var bold: Boolean = false,
    var italic: Boolean = false,
    var underline: Boolean = false,
    var strike: Boolean = false,
    var halfPoints: Int? = null,
    var color: Int = 0,
    var font: Int = -1,
    var hidden: Boolean = false,
) {
    fun copy() = CharProps(bold, italic, underline, strike, halfPoints, color, font, hidden)
}

private class ParaProps(
    var align: Alignment = Alignment.START,
    var style: Int = 0,
    var outline: Int = -1,
    var inTable: Boolean = false,
    var list: Boolean = false,
) {
    fun copy() = ParaProps(align, style, outline, inTable, list)
}

/** Where the text of the current group goes. */
private enum class Dest { BODY, SKIP, FONT_TABLE, COLOR_TABLE, STYLE_SHEET, LIST_TEXT }

private class GroupState(
    val chars: CharProps,
    val para: ParaProps,
    var dest: Dest,
    var uc: Int,
)

private class RtfParser(private val src: ByteArray) {
    private var pos = 0
    private var state = GroupState(CharProps(), ParaProps(), Dest.BODY, 1)
    private val stack = ArrayList<GroupState>()
    private var skipChars = 0
    private var lossy = false

    private var defaultCharset: Charset = Charset.forName("windows-1252")
    private var defaultFont = 0
    private val fontCharsets = HashMap<Int, Charset>()
    private val colors = ArrayList<Int?>()
    private val styleNames = HashMap<Int, String>()

    // Text being collected for a table entry (font name, style name, colour) or list label.
    private val destText = StringBuilder()
    private var destNumber = 0
    private var colorParts = intArrayOf(-1, -1, -1)
    private val listLabel = StringBuilder()

    private val paragraphs = ArrayList<Paragraph>()
    private val embeds = HashMap<Int, Embed>()
    private val runs = ArrayList<TextRun>()
    private val text = StringBuilder()
    private var runProps: CharProps? = null
    private var paraList = ListType.NONE

    // Tables: cells of the current row, rows of the current table.
    private val cell = StringBuilder()
    private val row = ArrayList<String>()
    private val table = ArrayList<List<String>>()

    private val bytes = java.io.ByteArrayOutputStream()

    fun parse(): TextDocument {
        while (pos < src.size) {
            when (val c = src[pos].toInt() and 0xFF) {
                '{'.code -> { pos++; flushBytes(); stack += state; state = GroupState(state.chars.copy(), state.para.copy(), state.dest, state.uc) }
                '}'.code -> { pos++; flushBytes(); endGroup() }
                '\\'.code -> controlWord()
                '\r'.code, '\n'.code -> pos++
                else -> { pos++; if (skipChars > 0) skipChars-- else rawByte(c) }
            }
        }
        flushBytes()
        endParagraph(final = true)
        flushTable()
        val doc = TextDocument(paragraphs.ifEmpty { listOf(Paragraph(listOf(TextRun("")))) }, lossyImport = lossy, embeds = embeds)
        return doc
    }

    private fun endGroup() {
        val ending = state
        when (ending.dest) {
            Dest.FONT_TABLE -> destText.clear()
            Dest.STYLE_SHEET -> if (destText.isNotEmpty()) {
                styleNames[destNumber] = destText.toString().trim().trimEnd(';').lowercase()
                destText.clear()
            }
            else -> {}
        }
        state = stack.removeLastOrNull() ?: GroupState(CharProps(), ParaProps(), Dest.BODY, 1)
        if (ending.dest == Dest.LIST_TEXT && state.dest != Dest.LIST_TEXT) {
            val label = listLabel.toString().trim()
            listLabel.clear()
            if (label.isNotEmpty()) paraList = if (label.any { it.isLetterOrDigit() }) ListType.NUMBERED else ListType.BULLET
        }
    }

    // --- characters ---------------------------------------------------------------------------------------------

    private fun rawByte(b: Int) {
        if (state.dest == Dest.SKIP) return
        // Colour entries end at each ';', between the control words that set them.
        if (state.dest == Dest.COLOR_TABLE) { emit(b.toChar().toString()); return }
        bytes.write(b)
    }

    private fun charset(): Charset = fontCharsets[if (state.chars.font >= 0) state.chars.font else defaultFont] ?: defaultCharset

    private fun flushBytes() {
        if (bytes.size() == 0) return
        val s = String(bytes.toByteArray(), charset())
        bytes.reset()
        emit(s)
    }

    private fun emit(s: String) {
        when (state.dest) {
            Dest.SKIP -> {}
            Dest.FONT_TABLE -> destText.append(s)
            Dest.STYLE_SHEET -> destText.append(s)
            Dest.COLOR_TABLE -> for (ch in s) if (ch == ';') {
                colors += if (colorParts.all { it < 0 }) null else (colorParts[0].coerceAtLeast(0) shl 16) or (colorParts[1].coerceAtLeast(0) shl 8) or colorParts[2].coerceAtLeast(0)
                colorParts = intArrayOf(-1, -1, -1)
            }
            Dest.LIST_TEXT -> listLabel.append(s)
            Dest.BODY -> if (!state.chars.hidden) bodyText(s)
        }
    }

    private fun bodyText(s: String) {
        if (state.para.inTable) { cell.append(s); return }
        val p = state.chars
        val current = runProps
        if (current == null || !same(current, p)) {
            flushRun()
            runProps = p.copy()
        }
        text.append(s)
    }

    private fun same(a: CharProps, b: CharProps) =
        a.bold == b.bold && a.italic == b.italic && a.underline == b.underline && a.strike == b.strike && a.halfPoints == b.halfPoints && a.color == b.color

    private fun flushRun() {
        val p = runProps ?: return
        if (text.isNotEmpty()) {
            val rgb = colors.getOrNull(p.color)
            runs += TextRun(
                text.toString(),
                bold = p.bold, italic = p.italic, underline = p.underline, strike = p.strike,
                sizePt = p.halfPoints?.let { it / 2f },
                extraXml = rgb?.let { """<w:color w:val="${"%06X".format(it)}"/>""" },
            )
        }
        text.clear()
        runProps = null
    }

    // --- paragraphs and tables ----------------------------------------------------------------------------------

    private fun endParagraph(final: Boolean = false) {
        flushBytes()
        if (state.para.inTable && !final) { cell.append('\n'); return }
        flushRun()
        if (final && runs.isEmpty()) return
        flushTable()
        val para = state.para
        val name = styleNames[para.style].orEmpty()
        val style = when {
            name == "title" -> ParagraphStyle.TITLE
            name.startsWith("heading 1") || para.outline == 0 -> ParagraphStyle.HEADING1
            name.startsWith("heading 2") || para.outline == 1 -> ParagraphStyle.HEADING2
            name.startsWith("heading 3") || para.outline == 2 -> ParagraphStyle.HEADING3
            name == "quote" -> ParagraphStyle.QUOTE
            else -> ParagraphStyle.NORMAL
        }
        val list = if (paraList != ListType.NONE) paraList else if (para.list) ListType.BULLET else ListType.NONE
        paragraphs += Paragraph(runs.toList().ifEmpty { listOf(TextRun("")) }, style, list, para.align)
        runs.clear()
        paraList = ListType.NONE
    }

    private fun endCell() {
        flushBytes()
        row += cell.toString().trimEnd('\n')
        cell.clear()
    }

    private fun endRow() {
        flushBytes()
        if (cell.isNotBlank()) endCell()
        cell.clear()
        if (row.isNotEmpty()) table += row.toList()
        row.clear()
    }

    private fun flushTable() {
        if (table.isEmpty()) return
        val cols = table.maxOf { it.size }
        val id = embeds.size + 1
        embeds[id] = DocxTable.embed(DocxTable.create(table.size, cols, table))
        paragraphs += Paragraph(listOf(TextRun(EMBED_CHAR.toString(), embedId = id)))
        table.clear()
    }

    // --- control words ------------------------------------------------------------------------------------------

    private fun controlWord() {
        pos++ // backslash
        if (pos >= src.size) return
        val c = src[pos].toInt().toChar()
        if (!c.isLetter()) {
            pos++
            when (c) {
                '\'' -> {
                    val hex = String(src, pos, minOf(2, src.size - pos), Charsets.ISO_8859_1)
                    pos += 2
                    if (skipChars > 0) skipChars-- else hex.toIntOrNull(16)?.let { rawByte(it) }
                }
                '\\', '{', '}' -> if (skipChars > 0) skipChars-- else rawByte(c.code)
                '~' -> literal("\u00A0")
                '_' -> literal("\u2011")
                '-' -> {}
                '*' -> { flushBytes(); state.dest = Dest.SKIP }
                '\n', '\r' -> endParagraph()
                else -> {}
            }
            return
        }
        val start = pos
        while (pos < src.size && src[pos].toInt().toChar().isLetter()) pos++
        val word = String(src, start, pos - start, Charsets.ISO_8859_1)
        var param: Int? = null
        if (pos < src.size && (src[pos] == '-'.code.toByte() || src[pos].toInt().toChar().isDigit())) {
            val ps = pos
            pos++
            while (pos < src.size && src[pos].toInt().toChar().isDigit()) pos++
            param = String(src, ps, pos - ps, Charsets.ISO_8859_1).toIntOrNull()
        }
        if (pos < src.size && src[pos] == ' '.code.toByte()) pos++
        apply(word, param)
    }

    private fun literal(s: String) {
        flushBytes()
        if (skipChars > 0) { skipChars--; return }
        emit(s)
    }

    private fun skipDestination() {
        flushBytes()
        if (state.dest == Dest.BODY) lossy = true
        state.dest = Dest.SKIP
    }

    private fun apply(word: String, param: Int?) {
        val ch = state.chars
        val on = param != 0
        when (word) {
            // Destinations.
            "fonttbl" -> { flushBytes(); state.dest = Dest.FONT_TABLE }
            "colortbl" -> { flushBytes(); state.dest = Dest.COLOR_TABLE; colors.clear() }
            "stylesheet" -> { flushBytes(); state.dest = Dest.STYLE_SHEET }
            "listtext", "pntext" -> { flushBytes(); state.dest = Dest.LIST_TEXT; listLabel.clear() }
            "info", "pict", "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf",
            "footnote", "annotation", "object", "fldinst", "themedata", "colorschememapping", "datastore",
            "latentstyles", "listtable", "listoverridetable", "rsidtbl", "generator", "xmlnstbl", "mmathPr",
            "pgdsctbl", "filetbl", "revtbl", "bkmkstart", "bkmkend", "nonshppict", "shp", "shppict",
            -> if (word == "pict" || word == "shp" || word == "object" || word == "footnote") skipDestination() else { flushBytes(); state.dest = Dest.SKIP }
            "pn" -> { flushBytes(); state.para.list = true; state.dest = Dest.SKIP }

            // Document settings.
            "ansicpg" -> param?.let { cp -> runCatching { Charset.forName("windows-$cp") }.getOrNull()?.let { defaultCharset = it } }
            "mac" -> defaultCharset = runCatching { Charset.forName("x-MacRoman") }.getOrDefault(defaultCharset)
            "pc" -> defaultCharset = runCatching { Charset.forName("IBM437") }.getOrDefault(defaultCharset)
            "pca" -> defaultCharset = runCatching { Charset.forName("IBM850") }.getOrDefault(defaultCharset)
            "deff" -> defaultFont = param ?: 0
            "f" -> if (state.dest == Dest.FONT_TABLE) { flushBytes(); destNumber = param ?: 0 } else { flushBytes(); ch.font = param ?: 0 }
            "fcharset" -> if (state.dest == Dest.FONT_TABLE) charsetFor(param ?: 0)?.let { fontCharsets[destNumber] = it }
            "red" -> colorParts[0] = param ?: 0
            "green" -> colorParts[1] = param ?: 0
            "blue" -> colorParts[2] = param ?: 0
            "s" -> if (state.dest == Dest.STYLE_SHEET) { flushBytes(); destText.clear(); destNumber = param ?: 0 } else state.para.style = param ?: 0
            "uc" -> state.uc = param ?: 1
            "u" -> {
                flushBytes()
                val code = (param ?: 0).let { if (it < 0) it + 65536 else it }
                emit(String(Character.toChars(code)))
                skipChars = state.uc
            }

            // Characters.
            "b" -> { flushBytes(); ch.bold = on }
            "i" -> { flushBytes(); ch.italic = on }
            "ul", "uld", "uldb", "ulw", "ulth", "uldash", "ulwave" -> { flushBytes(); ch.underline = on }
            "ulnone" -> { flushBytes(); ch.underline = false }
            "strike", "striked" -> { flushBytes(); ch.strike = on }
            "fs" -> { flushBytes(); ch.halfPoints = param?.takeIf { it != 24 } }
            "cf" -> { flushBytes(); ch.color = param ?: 0 }
            "v" -> { flushBytes(); ch.hidden = on }
            "plain" -> { flushBytes(); state.chars.apply { bold = false; italic = false; underline = false; strike = false; halfPoints = null; color = 0; hidden = false } }

            // Special characters.
            "par", "sect" -> endParagraph()
            "line" -> literal("\n")
            "tab" -> literal("\t")
            "emdash" -> literal("\u2014")
            "endash" -> literal("\u2013")
            "emspace", "enspace", "qmspace" -> literal(" ")
            "bullet" -> literal("\u2022")
            "lquote" -> literal("\u2018")
            "rquote" -> literal("\u2019")
            "ldblquote" -> literal("\u201C")
            "rdblquote" -> literal("\u201D")
            "page", "column" -> {}

            // Paragraphs.
            "pard" -> { flushBytes(); state.para.apply { align = Alignment.START; style = 0; outline = -1; inTable = false; list = false } }
            "ql" -> state.para.align = Alignment.START
            "qc" -> state.para.align = Alignment.CENTER
            "qr" -> state.para.align = Alignment.END
            "qj" -> state.para.align = Alignment.JUSTIFY
            "outlinelevel" -> state.para.outline = param ?: -1
            "ls" -> state.para.list = true
            "intbl" -> { flushBytes(); if (!state.para.inTable) { flushRun(); if (runs.isNotEmpty()) endParagraph() }; state.para.inTable = true }
            "cell" -> endCell()
            "row" -> endRow()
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
}

/** Writes the text model as RTF readable by Word, WordPad, TextEdit and LibreOffice. */
private object RtfWriter {

    fun write(doc: TextDocument): String {
        val colors = LinkedHashMap<Int, Int>()
        fun colorOf(run: TextRun): Int? {
            val hex = run.extraXml?.let { Regex("""w:color w:val="([0-9A-Fa-f]{6})"""").find(it)?.groupValues?.get(1) } ?: return null
            val rgb = hex.toInt(16)
            return colors.getOrPut(rgb) { colors.size + 1 }
        }
        val body = StringBuilder()
        for (p in doc.paragraphs) {
            val tableEmbed = p.runs.singleOrNull()?.embedId?.let { doc.embeds[it] }?.takeIf { it.kind == EmbedKind.TABLE }
            if (tableEmbed != null && tableEmbed.tableRows.isNotEmpty()) {
                table(body, tableEmbed.tableRows)
                continue
            }
            body.append("\\pard\\plain")
            body.append(
                when (p.alignment) {
                    Alignment.CENTER -> "\\qc"
                    Alignment.END -> "\\qr"
                    Alignment.JUSTIFY -> "\\qj"
                    Alignment.START -> "\\ql"
                },
            )
            val (styleSize, styleBold, outline) = when (p.style) {
                ParagraphStyle.TITLE -> Triple(52, true, -1)
                ParagraphStyle.HEADING1 -> Triple(36, true, 0)
                ParagraphStyle.HEADING2 -> Triple(30, true, 1)
                ParagraphStyle.HEADING3 -> Triple(26, true, 2)
                ParagraphStyle.QUOTE -> Triple(24, false, -1)
                ParagraphStyle.NORMAL -> Triple(24, false, -1)
            }
            when (p.style) {
                ParagraphStyle.TITLE -> body.append("\\s1")
                ParagraphStyle.HEADING1 -> body.append("\\s2")
                ParagraphStyle.HEADING2 -> body.append("\\s3")
                ParagraphStyle.HEADING3 -> body.append("\\s4")
                ParagraphStyle.QUOTE -> body.append("\\s5\\li720\\i")
                ParagraphStyle.NORMAL -> {}
            }
            if (outline >= 0) body.append("\\outlinelevel").append(outline)
            body.append("\\sb").append(if (p.style == ParagraphStyle.NORMAL) 0 else 240).append("\\sa120")
            if (p.list != ListType.NONE) body.append("\\fi-360\\li720")
            body.append(' ')
            if (p.list != ListType.NONE) {
                val n = if (p.list == ListType.NUMBERED) numberOf(doc, p) else 0
                body.append("{\\listtext\\pard\\plain ").append(if (p.list == ListType.BULLET) "\\u8226?" else "$n.").append("\\tab}")
            }
            for (run in p.runs) {
                if (run.embedId != null) continue
                body.append('{')
                if (run.bold || styleBold) body.append("\\b")
                if (run.italic) body.append("\\i")
                if (run.underline) body.append("\\ul")
                if (run.strike) body.append("\\strike")
                body.append("\\fs").append(run.sizePt?.let { (it * 2).toInt() } ?: styleSize)
                colorOf(run)?.let { body.append("\\cf").append(it) }
                body.append(' ').append(escape(run.text)).append('}')
            }
            body.append("\\par\n")
        }
        val sb = StringBuilder()
        sb.append("{\\rtf1\\ansi\\ansicpg1252\\deff0\\uc1\n")
        sb.append("{\\fonttbl{\\f0\\fswiss\\fcharset0 Helvetica;}}\n")
        sb.append("{\\colortbl;")
        for (rgb in colors.keys) sb.append("\\red${(rgb shr 16) and 255}\\green${(rgb shr 8) and 255}\\blue${rgb and 255};")
        sb.append("}\n")
        sb.append("{\\stylesheet{\\s0 Normal;}{\\s1 Title;}{\\s2 heading 1;}{\\s3 heading 2;}{\\s4 heading 3;}{\\s5 Quote;}}\n")
        sb.append("\\viewkind4\\f0\\fs24\n")
        sb.append(body)
        sb.append("}\n")
        return sb.toString()
    }

    private fun numberOf(doc: TextDocument, p: Paragraph): Int {
        val i = doc.paragraphs.indexOf(p)
        var n = 0
        var j = i
        while (j >= 0 && doc.paragraphs[j].list == ListType.NUMBERED) { n++; j-- }
        return n
    }

    private fun table(sb: StringBuilder, rows: List<List<String>>) {
        val cols = rows.maxOf { it.size }.coerceAtLeast(1)
        val width = 9000 / cols
        for (row in rows) {
            sb.append("\\trowd\\trgaph108")
            for (c in 1..cols) sb.append("\\clbrdrt\\brdrs\\clbrdrl\\brdrs\\clbrdrb\\brdrs\\clbrdrr\\brdrs\\cellx").append(width * c)
            sb.append('\n')
            for (c in 0 until cols) sb.append("\\pard\\intbl ").append(escape(row.getOrNull(c).orEmpty())).append("\\cell\n")
            sb.append("\\row\n")
        }
        sb.append("\\pard\n")
    }

    fun escape(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            when {
                ch == '\\' || ch == '{' || ch == '}' -> sb.append('\\').append(ch)
                ch == '\n' -> sb.append("\\line ")
                ch == '\t' -> sb.append("\\tab ")
                ch == EMBED_CHAR -> {}
                ch.code < 0x80 -> sb.append(ch)
                else -> sb.append("\\u").append(ch.code.toShort().toInt()).append('?')
            }
        }
        return sb.toString()
    }
}
