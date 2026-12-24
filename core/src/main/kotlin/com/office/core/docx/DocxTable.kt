package com.office.core.docx

import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.LINE_BREAK
import com.office.core.text.RichText
import com.office.core.text.Wrapper
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlText
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren

/**
 * Edits the cell text and shape of a `w:tbl` while keeping its formatting. Cells whose text did not
 * change are written back untouched; changed cells keep their cell, paragraph and first run properties.
 */
object DocxTable {

    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    /** Cell text per row; paragraphs inside a cell are joined with a newline. */
    fun rows(tbl: XmlElement): List<List<String>> = parts(tbl, "tr").map { tr -> parts(tr, "tc").map { cellText(it) } }

    /** The rows of a table or the cells of a row ([name] "tr" or "tc"), also the ones that stand in content controls. */
    internal fun parts(e: XmlElement, name: String): List<XmlElement> = e.elements.flatMap { c ->
        when (c.localName) {
            name -> listOf(c)
            "sdt" -> c.child("sdtContent")?.let { parts(it, name) }.orEmpty()
            "customXml" -> parts(c, name)
            else -> emptyList()
        }
    }

    /** [e] with what [change] gives in place of each of its [parts]; a content control that loses all of them goes too. */
    private fun rebuilt(e: XmlElement, name: String, change: (XmlElement) -> List<XmlNode>): XmlElement = e.withChildren(
        e.children.flatMap { n ->
            when {
                n !is XmlElement -> listOf(n)
                n.localName == name -> change(n)
                n.localName == "sdt" || n.localName == "sdtContent" || n.localName == "customXml" ->
                    if (parts(if (n.localName == "sdt") n.child("sdtContent") ?: n else n, name).isEmpty()) listOf(n)
                    else rebuilt(n, name, change).let { if (parts(if (it.localName == "sdt") it.child("sdtContent") ?: it else it, name).isEmpty()) emptyList() else listOf(it) }
                else -> listOf(n)
            }
        },
    )

    fun rows(xml: String): List<List<String>> = rows(XmlParser.parse(xml))

    fun embed(xml: String): Embed = embed(XmlParser.parse(xml), xml)

    internal fun embed(tbl: XmlElement, xml: String = XmlWriter.write(tbl)): Embed {
        val rows = rows(tbl)
        val cols = rows.maxOfOrNull { it.size } ?: 0
        return Embed(EmbedKind.TABLE, xml, block = true, label = "${rows.size}×$cols", tableRows = rows)
    }

    /** What a cell shows, one line per paragraph; tables and pictures inside of it do not count. */
    private fun cellText(tc: XmlElement): String {
        val sb = StringBuilder()
        fun walk(e: XmlElement) {
            when (e.localName) {
                "t" -> sb.append(DocxReader.words(e))
                "tab", "ptab" -> sb.append('\t')
                "br", "cr" -> if (e.attr("type").let { it == null || it == "textWrapping" }) sb.append('\n')
                "noBreakHyphen" -> sb.append('\u2011')
                "softHyphen" -> sb.append('\u00AD')
                "pPr", "rPr", "sdtPr", "sdtEndPr", "drawing", "pict", "object", "AlternateContent", "instrText", "delText", "delInstrText", "del", "moveFrom" -> {}
                else -> e.elements.forEach(::walk)
            }
        }
        var first = true
        fun blocks(e: XmlElement) {
            for (c in e.elements) when (c.localName) {
                "p" -> { if (!first) sb.append('\n'); first = false; walk(c) }
                "sdt" -> c.child("sdtContent")?.let(::blocks)
                "customXml" -> blocks(c)
            }
        }
        blocks(tc)
        return sb.toString().trim()
    }

    /**
     * Rewrites [xml] so it holds [newRows]. [rowMap] and [colMap] give, for each new row/column, the
     * index of the original one it comes from, or null for an inserted one.
     */
    fun edit(xml: String, newRows: List<List<String>>, rowMap: List<Int?>, colMap: List<Int?>): String {
        require(rowMap.size == newRows.size)
        val tbl = XmlParser.parse(xml)
        val p = tbl.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }
        val origRows = tbl.children("tr")
        if (origRows.isEmpty() || newRows.isEmpty() || colMap.isEmpty()) return xml
        val origCols = origRows.maxOf { it.children("tc").size }
        val shapeChanged = colMap.size != origCols || colMap.withIndex().any { (i, c) -> c != i }

        val grid = tbl.child("tblGrid")
        val origWidths = grid?.children("gridCol")?.map { it.attr("w")?.toIntOrNull() ?: 0 }.orEmpty()
        val total = origWidths.sum().takeIf { it > 0 } ?: 9000
        val newWidth = total / colMap.size

        val trs = newRows.mapIndexed { i, texts ->
            val src = rowMap[i]?.let { origRows.getOrNull(it) }
            val baseRow = src ?: origRows.last()
            val cells = baseRow.children("tc")
            val tcs = colMap.mapIndexed { j, c ->
                val origCell = c?.let { cells.getOrNull(it) }
                val text = texts.getOrElse(j) { "" }
                val tc = when {
                    origCell != null && src != null && cellText(origCell) == text -> origCell
                    origCell != null && src != null -> setText(origCell, text, p)
                    else -> setText(withoutMerge(blankCell(origCell ?: cells.lastOrNull() ?: emptyCell(p), p)), text, p)
                }
                if (shapeChanged) withWidth(tc, newWidth, p) else tc
            }
            val others = baseRow.children.filter { it !is XmlElement || it.localName != "tc" }
                .map { if (src == null && it is XmlElement && it.localName == "trPr") stripChildren(it, "tblHeader") else it }
                .filterIsInstance<XmlElement>()
            baseRow.withChildren(others + tcs).let { if (src == null) it.withoutIds() else it }
        }

        val children = ArrayList<XmlNode>()
        var rowsPlaced = false
        for (c in tbl.children) {
            if (c !is XmlElement) continue
            when (c.localName) {
                "tr" -> if (!rowsPlaced) { children += trs; rowsPlaced = true }
                "tblGrid" -> children += if (shapeChanged) gridOf(c.name, p, colMap.size, newWidth) else c
                else -> children += c
            }
        }
        return XmlWriter.write(tbl.withChildren(children))
    }

    // --- single steps used when a table is edited in place -------------------------------------

    /** True when every row has the same cells and nothing is merged, so columns can be added or removed. */
    fun isRegular(xml: String): Boolean = runCatching {
        val tbl = XmlParser.parse(xml)
        val rows = tbl.children("tr")
        val counts = rows.map { it.children("tc").size }.distinct()
        counts.size == 1 && rows.size == parts(tbl, "tr").size && rows.none { parts(it, "tc").size != counts[0] } && rows.none { tr ->
            tr.children("tc").any { tc ->
                val pr = tc.child("tcPr")
                (pr?.child("gridSpan")?.attr("val")?.toIntOrNull() ?: 1) > 1 || pr?.child("vMerge") != null || pr?.child("hMerge") != null
            }
        }
    }.getOrDefault(false)

    /** [xml] with the text of cell [tc] of row [row] replaced; every other cell is left as it is. */
    fun setCellText(xml: String, row: Int, tc: Int, text: String): String {
        val tbl = XmlParser.parse(xml)
        val p = prefix(tbl)
        var r = -1
        var changed = false
        val out = rebuilt(tbl, "tr") { tr ->
            if (++r != row) return@rebuilt listOf(tr)
            var c = -1
            listOf(rebuilt(tr, "tc") { cell -> listOf(if (++c != tc || cellText(cell) == text) cell else setText(cell, text, p).also { changed = true }) })
        }
        return if (changed) XmlWriter.write(out) else xml
    }

    /**
     * [xml] with an empty row inserted at index [at], shaped like row [like] (same cells and widths, no
     * text, no vertical merge, not a repeated header).
     */
    fun insertRow(xml: String, at: Int, like: Int): String {
        val tbl = XmlParser.parse(xml)
        val p = prefix(tbl)
        val rows = parts(tbl, "tr")
        if (rows.isEmpty()) return xml
        val model = rows[like.coerceIn(0, rows.lastIndex)]
        val plain = model.children.filter { it is XmlElement && it.localName !in DocxReader.MARKS && it.localName != "sdt" && it.localName != "customXml" && it.localName != "tc" }
        val blank = model.withChildren(
            plain.map { if (it is XmlElement && it.localName == "trPr") stripChildren(it, "tblHeader") else it } + parts(model, "tc").map { tc ->
                blankCell(tc, p).let { cell ->
                    val pr = cell.child("tcPr")
                    if (pr == null) cell else cell.withChildren(cell.children.map { if (it === pr) stripChildren(pr, "vMerge") else it })
                }
            },
        ).withoutIds()
        val target = at.coerceIn(0, rows.size)
        var r = -1
        return XmlWriter.write(rebuilt(tbl, "tr") { tr ->
            r++
            if (r == target) listOf(blank, tr) else if (r == rows.lastIndex && target == rows.size) listOf(tr, blank) else listOf(tr)
        })
    }

    /** [xml] without row [row]; a table keeps at least one row. */
    fun deleteRow(xml: String, row: Int): String {
        val tbl = XmlParser.parse(xml)
        if (parts(tbl, "tr").size <= 1) return xml
        var r = -1
        return XmlWriter.write(rebuilt(tbl, "tr") { tr -> if (++r == row) emptyList() else listOf(tr) })
    }

    /** [xml] with an empty column inserted before column [at] (regular tables only; widths are shared out again). */
    fun insertColumn(xml: String, at: Int): String {
        if (!isRegular(xml)) return xml
        val rows = rows(xml)
        val cols = rows.maxOfOrNull { it.size } ?: return xml
        val target = at.coerceIn(0, cols)
        val colMap = (0 until cols).map { it as Int? }.toMutableList().apply { add(target, null) }
        val newRows = rows.map { r -> r.toMutableList().apply { while (size < cols) add(""); add(target, "") } }
        return edit(xml, newRows, rows.indices.map { it }, colMap)
    }

    /** [xml] without column [col] (regular tables only); a table keeps at least one column. */
    fun deleteColumn(xml: String, col: Int): String {
        if (!isRegular(xml)) return xml
        val rows = rows(xml)
        val cols = rows.maxOfOrNull { it.size } ?: return xml
        if (cols <= 1 || col !in 0 until cols) return xml
        val colMap = (0 until cols).filter { it != col }.map { it as Int? }
        val newRows = rows.map { r -> r.filterIndexed { i, _ -> i != col } }
        return edit(xml, newRows, rows.indices.map { it }, colMap)
    }

    private fun prefix(tbl: XmlElement) = tbl.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }

    /** A new bordered table with [rows] × [cols] cells, sized to a typical page width. */
    fun create(rows: Int, cols: Int, texts: List<List<String>> = emptyList()): String {
        val width = 9000 / cols
        val border = { side: String -> """<w:$side w:val="single" w:sz="4" w:space="0" w:color="A0A6B0"/>""" }
        val sb = StringBuilder()
        sb.append("""<w:tbl xmlns:w="$W"><w:tblPr><w:tblW w:w="${width * cols}" w:type="dxa"/><w:tblBorders>""")
        listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach { sb.append(border(it)) }
        sb.append("""</w:tblBorders><w:tblLayout w:type="fixed"/><w:tblCellMar><w:left w:w="108" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar><w:tblLook w:val="04A0" w:firstRow="1" w:lastRow="0" w:firstColumn="1" w:lastColumn="0" w:noHBand="0" w:noVBand="1"/></w:tblPr>""")
        sb.append("<w:tblGrid>")
        repeat(cols) { sb.append("""<w:gridCol w:w="$width"/>""") }
        sb.append("</w:tblGrid>")
        for (r in 0 until rows) {
            sb.append("<w:tr>")
            for (c in 0 until cols) {
                sb.append("""<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/></w:tcPr>""")
                val text = texts.getOrNull(r)?.getOrNull(c).orEmpty()
                text.split('\n').forEach { line ->
                    sb.append("<w:p>")
                    if (r == 0) sb.append("<w:pPr><w:rPr><w:b/></w:rPr></w:pPr>")
                    if (line.isNotEmpty()) {
                        sb.append("<w:r>")
                        if (r == 0) sb.append("<w:rPr><w:b/></w:rPr>")
                        sb.append("""<w:t xml:space="preserve">""").append(com.office.core.xml.xmlEscape(line)).append("</w:t></w:r>")
                    }
                    sb.append("</w:p>")
                }
                sb.append("</w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
        return sb.toString()
    }

    // --- helpers -------------------------------------------------------------------------------

    private fun el(name: String, attrs: Map<String, String> = emptyMap(), children: List<XmlNode> = emptyList()) =
        XmlElement(name, attrs, children)

    private fun emptyCell(p: String) = el("${p}tc", children = listOf(el("${p}p")))

    private fun stripChildren(e: XmlElement, vararg names: String) =
        e.withChildren(e.children.filter { it !is XmlElement || it.localName !in names })

    private fun withoutMerge(tc: XmlElement): XmlElement {
        val pr = tc.child("tcPr") ?: return tc
        return tc.withChildren(tc.children.map { if (it === pr) stripChildren(pr, "gridSpan", "vMerge", "hMerge") else it })
    }

    /** Ids that Word gives to paragraphs and rows occur only once in a document. */
    private fun XmlElement.withoutIds() = XmlElement(name, attributes.filterKeys { it.substringAfter(':').let { k -> k != "paraId" && k != "textId" } }, children)

    /** An empty cell that looks like [tc]: text typed into it gets the font of the text that was there. */
    private fun blankCell(tc: XmlElement, p: String): XmlElement {
        val first = tc.child("p")
        val pPr = first?.child("pPr")
        val rPr = first?.descendants("r")?.firstOrNull { it.child("t") != null }?.child("rPr") ?: pPr?.child("rPr")
        val kept = pPr?.elements?.filter { it.localName != "rPr" && it.localName != "sectPr" && it.localName != "pPrChange" }.orEmpty()
        val mark = rPr?.let { stripChildren(it, "rStyle", "rPrChange", "ins", "del", "moveFrom", "moveTo") }?.takeIf { it.elements.isNotEmpty() }
        val props = kept + listOfNotNull(mark?.let { el("${p}rPr", children = it.children) })
        val paragraph = el("${p}p", children = if (props.isEmpty()) emptyList() else listOf(el("${p}pPr", children = props)))
        return tc.withChildren(listOfNotNull(tc.child("tcPr")) + paragraph)
    }

    /**
     * [tc] with [text] in place of what [cellText] shows for it. Only what differs is touched: a bold word, a link or a
     * picture elsewhere in the cell stays.
     */
    private fun setText(tc: XmlElement, text: String, p: String): XmlElement =
        runCatching { changed(tc, text) }.getOrNull() ?: replaced(tc, text, p)

    private fun changed(tc: XmlElement, text: String): XmlElement? {
        val doc = DocxReader.readCell(tc)
        val model = RichText.fromDocument(doc)
        // Each letter that is shown, with its place in the model; the text of a link stands for one character there.
        val shown = StringBuilder()
        val places = ArrayList<Int>()
        val inside = ArrayList<Int>()
        fun show(s: String, at: Int, embed: Boolean) { for ((k, c) in s.withIndex()) { shown.append(c); places += at; inside += if (embed) k else -1 } }
        for (i in model.text.indices) {
            val embed = model.styles[i].embedId?.let { doc.embeds[it] }
            when {
                embed == null -> show(if (model.text[i] == LINE_BREAK) "\n" else model.text[i].toString(), i, false)
                embed.label == DocxReader.MARKER_LABEL || embed.block -> {}
                embed.kind == EmbedKind.LINK || embed.kind == EmbedKind.EQUATION || "fldSimple" in embed.xml.take(20) -> show(embed.label, i, true)
            }
        }
        val lead = shown.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) shown.length else it }
        val old = shown.toString().trim()
        if (old != cellText(tc)) return null
        if (old == text) return tc

        var a = 0
        while (a < minOf(old.length, text.length) && old[a] == text[a]) a++
        var z = 0
        while (z < minOf(old.length, text.length) - a && old[old.length - 1 - z] == text[text.length - 1 - z]) z++
        var from = lead + a
        var to = lead + old.length - z
        var insert = text.substring(a, text.length - z)
        // A link that is changed becomes text.
        if (from < shown.length && inside[from] > 0) { val n = inside[from]; insert = shown.substring(from - n, from) + insert; from -= n }
        if (to > 0 && to <= shown.length && inside[to - 1] >= 0 && to < shown.length && inside[to] > 0) {
            var end = to
            while (end < shown.length && inside[end] > 0) end++
            insert += shown.substring(to, end)
            to = end
        }
        val start: Int
        val end: Int
        if (from < to) { start = places[from]; end = places[to - 1] + 1 }
        else {
            // Text goes on behind the letter before it, or in front of the first one.
            start = when {
                from > 0 && from <= places.size -> places[from - 1] + 1
                places.isNotEmpty() -> places[0]
                else -> model.styles.indexOfFirst { s -> s.embedId?.let { doc.embeds[it]?.wrapper } == Wrapper.CLOSE_INLINE }.takeIf { it >= 0 } ?: 0
            }
            end = start
        }
        val at = if (from < to) start else (start - 1).coerceAtLeast(0)
        val style = model.styles.getOrNull(at)?.takeIf { it.embedId == null && model.text.getOrNull(at) != '\n' } ?: model.typingStyleAt(start, LOOKS)
        val next = model.replace(start, end, insert, style)
        val xml = DocxWriter.paragraphs(next.toDocument(embeds = doc.embeds))
        val content = XmlParser.parse("<x>$xml</x>").children
        return tc.withChildren(listOfNotNull(tc.child("tcPr")) + content)
    }

    private val LOOKS by lazy { DocxFormatting(null) }

    /** The plain way for cells that hold something unusual: all of the text in the look of its first letter. */
    private fun replaced(tc: XmlElement, text: String, p: String): XmlElement {
        val tcPr = tc.child("tcPr")
        val firstP = tc.child("p")
        val pPr = firstP?.child("pPr")
        val rPr = firstP?.descendants("r")?.firstOrNull()?.child("rPr")
        val others = tc.elements.filter { it.localName != "tcPr" && it.localName != "p" }
        val paragraphs = text.split('\n').map { line ->
            val pc = ArrayList<XmlNode>()
            pPr?.let { pc += it }
            if (line.isNotEmpty()) {
                val rc = ArrayList<XmlNode>()
                rPr?.let { rc += it }
                rc += el("${p}t", mapOf("xml:space" to "preserve"), listOf(XmlText(line)))
                pc += el("${p}r", children = rc)
            }
            el("${p}p", children = pc)
        }
        return tc.withChildren(listOfNotNull(tcPr) + others + paragraphs)
    }

    private fun withWidth(tc: XmlElement, width: Int, p: String): XmlElement {
        val tcW = el("${p}tcW", mapOf("${p}w" to width.toString(), "${p}type" to "dxa"))
        val tcPr = tc.child("tcPr")
        val newPr = if (tcPr == null) el("${p}tcPr", children = listOf(tcW))
        else {
            val kids = tcPr.children.filter { it !is XmlElement || it.localName != "tcW" }
            val idx = kids.indexOfFirst { it is XmlElement && it.localName == "cnfStyle" } + 1
            tcPr.withChildren(kids.toMutableList().apply { add(idx, tcW) })
        }
        val rest = tc.children.filter { it !is XmlElement || it.localName != "tcPr" }
        return tc.withChildren(listOf(newPr) + rest)
    }

    private fun gridOf(name: String, p: String, cols: Int, width: Int) =
        el(name, children = List(cols) { el("${p}gridCol", mapOf("${p}w" to width.toString())) })
}
