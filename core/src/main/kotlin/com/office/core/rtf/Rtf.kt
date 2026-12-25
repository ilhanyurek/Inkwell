package com.office.core.rtf

import com.office.core.docx.DocxReader
import com.office.core.text.Alignment
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.ListType
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.drawing.PictureSize

/**
 * Rich Text Format, as written by Word, WordPad, TextEdit and LibreOffice: paragraphs, looks of text, alignment, headings,
 * lists, tables, pictures, links and notes. What we do not show stays in the file when it is saved.
 */
object Rtf {
    const val MIME = "application/rtf"

    fun isRtf(bytes: ByteArray): Boolean {
        var i = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) i = 3
        while (i < bytes.size && bytes[i].toInt().toChar().isWhitespace()) i++
        return String(bytes, i, minOf(5, bytes.size - i), Charsets.ISO_8859_1) == "{\\rtf"
    }

    fun read(bytes: ByteArray): TextDocument = RtfReader(bytes).read().document

    /** [doc] as a file. With the [original] that it was read from, only what was changed is written anew. */
    fun write(doc: TextDocument, original: ByteArray? = null): ByteArray {
        if (original != null) runCatching {
            val saved = RtfSaver(original, doc).save()
            if (said(read(saved)) == said(doc)) return saved
        }
        return RtfWriter.write(doc).toByteArray(Charsets.US_ASCII)
    }

    /** What a reader sees, to be sure that nothing gets lost. */
    private fun said(doc: TextDocument) = doc.paragraphs.flatMap { p -> p.runs.mapNotNull { r -> r.embedId?.let(doc.embeds::get)?.let { it.kind to it.tableRows } } } to doc.paragraphs.flatMap { it.text.split(EMBED_CHAR, '\n') }.filter { it.isNotBlank() }
}

/** Writes the text model as RTF readable by Word, WordPad, TextEdit and LibreOffice. */
internal object RtfWriter {

    fun nameOf(style: ParagraphStyle) = when (style) {
        ParagraphStyle.TITLE -> "Title"
        ParagraphStyle.HEADING1 -> "heading 1"
        ParagraphStyle.HEADING2 -> "heading 2"
        ParagraphStyle.HEADING3 -> "heading 3"
        ParagraphStyle.QUOTE -> "Quote"
        ParagraphStyle.NORMAL -> "Normal"
    }

    /** The size of headings in half points. */
    fun sizeOf(style: ParagraphStyle): Int? = when (style) {
        ParagraphStyle.TITLE -> 52
        ParagraphStyle.HEADING1 -> 36
        ParagraphStyle.HEADING2 -> 30
        ParagraphStyle.HEADING3 -> 26
        else -> null
    }

    fun level(style: ParagraphStyle) = when (style) { ParagraphStyle.HEADING1 -> 0; ParagraphStyle.HEADING2 -> 1; ParagraphStyle.HEADING3 -> 2; else -> -1 }

    fun alignment(a: Alignment) = when (a) { Alignment.CENTER -> "\\qc"; Alignment.END -> "\\qr"; Alignment.JUSTIFY -> "\\qj"; Alignment.START -> "\\ql" }

    /** The bullet or number that old programs show; others count for themselves. */
    fun label(list: ListType, number: Int) = "{\\listtext\\pard\\plain " + (if (list == ListType.BULLET) "\\uc1\\u8226?" else "$number.") + "\\tab}"

    private fun id(list: ListType) = if (list == ListType.BULLET) 1927001 else 1927002

    fun list(list: ListType): String {
        val level = if (list == ListType.BULLET) "\\levelnfc23\\levelnfcn23\\leveljc0\\leveljcn0\\levelfollow0\\levelstartat1{\\leveltext\\'01\\uc1\\u8226 ?;}{\\levelnumbers;}"
        else "\\levelnfc0\\levelnfcn0\\leveljc0\\leveljcn0\\levelfollow0\\levelstartat1{\\leveltext\\'02\\'00.;}{\\levelnumbers\\'01;}"
        return "{\\list\\listtemplateid${id(list)}\\listsimple1{\\listlevel$level\\fi-360\\li720}{\\listname ;}\\listid${id(list)}}"
    }

    fun override(list: ListType, number: Int) = "{\\listoverride\\listid${id(list)}\\listoverridecount0\\ls$number}"

    /** The picture of [embed] in the file, or null when there is none that others can read. */
    fun picture(embed: Embed?): String? {
        val media = embed?.media ?: return null
        val kind = when (media.contentType) { "image/png" -> "pngblip"; "image/jpeg" -> "jpegblip"; else -> return null }
        val size = PictureSize.of(media.bytes) ?: return null
        val sb = StringBuilder(media.bytes.size * 2 + 100)
        sb.append("{\\pict\\").append(kind).append("\\picw").append(size.width).append("\\pich").append(size.height)
        sb.append("\\picwgoal").append((size.widthPt * 20).toInt()).append("\\pichgoal").append((size.heightPt * 20).toInt()).append(' ')
        for (b in media.bytes) sb.append(HEX[(b.toInt() shr 4) and 15]).append(HEX[b.toInt() and 15])
        return sb.append('}').toString()
    }

    private const val HEX = "0123456789abcdef"

    fun write(doc: TextDocument): String {
        val colors = LinkedHashMap<Int, Int>()
        fun colorOf(run: TextRun): Int? {
            val hex = run.extraXml?.let { COLOR.find(it)?.groupValues?.get(1) } ?: return null
            return colors.getOrPut(hex.toInt(16)) { colors.size + 1 }
        }
        val body = StringBuilder()
        var number = 0
        for (p in doc.paragraphs) {
            number = if (p.list == ListType.NUMBERED) number + 1 else 0
            val tableEmbed = p.runs.singleOrNull()?.embedId?.let { doc.embeds[it] }?.takeIf { it.kind == EmbedKind.TABLE }
            if (tableEmbed != null && tableEmbed.tableRows.isNotEmpty()) {
                table(body, tableEmbed.tableRows)
                continue
            }
            body.append("\\pard\\plain").append(alignment(p.alignment))
            when (p.style) {
                ParagraphStyle.TITLE -> body.append("\\s1")
                ParagraphStyle.HEADING1 -> body.append("\\s2")
                ParagraphStyle.HEADING2 -> body.append("\\s3")
                ParagraphStyle.HEADING3 -> body.append("\\s4")
                ParagraphStyle.QUOTE -> body.append("\\s5\\li720\\i")
                ParagraphStyle.NORMAL -> {}
            }
            level(p.style).let { if (it >= 0) body.append("\\outlinelevel").append(it) }
            body.append("\\sb").append(if (p.style == ParagraphStyle.NORMAL) 0 else 240).append("\\sa120")
            if (p.list != ListType.NONE) body.append("\\ls").append(if (p.list == ListType.BULLET) 1 else 2).append("\\ilvl0\\fi-360\\li720")
            body.append(' ')
            if (p.list != ListType.NONE) body.append(label(p.list, number))
            for (run in p.runs) {
                if (run.embedId != null) {
                    val e = doc.embeds[run.embedId] ?: continue
                    picture(e)?.let(body::append) ?: run { if (e.kind == EmbedKind.LINK || e.kind == EmbedKind.FIELD && e.label != DocxReader.MARKER_LABEL) body.append('{').append(escape(e.label)).append('}') }
                    continue
                }
                body.append('{')
                if (run.bold || sizeOf(p.style) != null) body.append("\\b")
                if (run.italic) body.append("\\i")
                if (run.underline) body.append("\\ul")
                if (run.strike) body.append("\\strike")
                body.append("\\fs").append(run.sizePt?.let { (it * 2).toInt() } ?: sizeOf(p.style) ?: 24)
                colorOf(run)?.let { body.append("\\cf").append(it) }
                run.extraXml?.let { if ("\"superscript\"" in it) body.append("\\super") else if ("\"subscript\"" in it) body.append("\\sub") }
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
        if (doc.paragraphs.any { it.list != ListType.NONE }) {
            sb.append("{\\*\\listtable").append(list(ListType.BULLET)).append(list(ListType.NUMBERED)).append("}\n")
            sb.append("{\\*\\listoverridetable").append(override(ListType.BULLET, 1)).append(override(ListType.NUMBERED, 2)).append("}\n")
        }
        sb.append("\\viewkind4\\f0\\fs24\n")
        sb.append(body)
        sb.append("}\n")
        return sb.toString()
    }

    private val COLOR = Regex("""w:color w:val="([0-9A-Fa-f]{6})"""")

    private fun table(sb: StringBuilder, rows: List<List<String>>) {
        val cols = rows.maxOf { it.size }.coerceAtLeast(1)
        val width = 9000 / cols
        for (row in rows) {
            sb.append("\\trowd\\trgaph108")
            for (c in 1..cols) sb.append("\\clbrdrt\\brdrs\\clbrdrl\\brdrs\\clbrdrb\\brdrs\\clbrdrr\\brdrs\\cellx").append(width * c)
            sb.append('\n')
            for (c in 0 until cols) sb.append("\\pard\\intbl ").append(escape(row.getOrNull(c).orEmpty()).replace("\\line ", "\\par ")).append("\\cell\n")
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
