package com.office.core.word

/** A cell of a table in rich text and in Word 97-2003 files: it only says where it ends. All lengths are twips. */
internal class OldCell(var right: Int) {
    /** What is in it, as paragraphs and tables of a .docx file. */
    var content = ""
    /** It has been joined to the cell on its left. */
    var joined = false
    /** Where it stands in cells that were joined from top to bottom. */
    var down = Down.ALONE
    val borders = Props.sides()
    val margins = Props.sides()
    val props = Props.cell()

    enum class Down { ALONE, FIRST, NEXT }
}

/** A row of such a table; every one of them brings all that is said about the table. */
internal class OldRow {
    var left = 0
    val cells = ArrayList<OldCell>()
    /** Lines and room for all cells that say nothing themselves. */
    val borders = Props.sides()
    val margins = Props.sides()
    val table = Props.table()
    val row = Props.row()
}

internal object OldTable {
    /** Edges that lie closer to each other than this belong together. */
    private const val CLOSE = 12

    /** One table or, where the rows have different places on the page, several. */
    fun xml(rows: List<OldRow>): String {
        val out = StringBuilder()
        var from = 0
        for (i in 1..rows.size) {
            if (i < rows.size && rows[i].table.position() == rows[from].table.position()) continue
            table(rows.subList(from, i), out)
            from = i
        }
        return out.toString()
    }

    private fun Props.position() = Props.table().also { t -> if ("tblpPr" in this) t.putAll(this); for (n in listOf("tblW", "tblLayout", "tblLook", "tblInd", "jc", "tblCellSpacing")) t.drop(n) }.inside() + ("bidiVisual" in this)

    private fun table(rows: List<OldRow>, out: StringBuilder) {
        for (r in rows) tidy(r)
        val edges = columns(rows)
        fun column(x: Int): Int = edges.binarySearch(x).let { if (it >= 0) it else -it - 2 }.coerceIn(0, edges.size - 1)

        val first = rows.first()
        out.append("<w:tbl>")
        val table = Props.table().also { it.putAll(first.table) }
        if ("tblW" !in table) table.set("tblW", "w" to 0, "type" to "auto")
        val room = first.margins["left", "w"]?.toIntOrNull() ?: 0
        if ((table["jc"] ?: "left") == "left" && edges.first() + room != 0) table.set("tblInd", "w" to edges.first() + room, "type" to "dxa")
        table.content("tblBorders", first.borders.inside())
        table.content("tblCellMar", first.margins.inside())
        out.append(table.within("tblPr").ifEmpty { "<w:tblPr/>" }).append("<w:tblGrid>")
        for (i in 1 until edges.size) out.append("<w:gridCol w:w=\"").append(edges[i] - edges[i - 1]).append("\"/>")
        out.append("</w:tblGrid>")

        val lines = first.borders.inside()
        val space = first.margins.inside()
        // The columns in which a cell goes on into the next row.
        var open = emptySet<Int>()
        rows.forEachIndexed { ri, r ->
            val row = Props.row().also { it.putAll(r.row) }
            val before = column(r.left)
            if (before > 0) { row.set("gridBefore", "val" to before); row.set("wBefore", "w" to r.left - edges.first(), "type" to "dxa") }
            val after = edges.size - 1 - column(r.cells.last().right)
            if (after > 0) { row.set("gridAfter", "val" to after); row.set("wAfter", "w" to edges.last() - r.cells.last().right, "type" to "dxa") }
            out.append("<w:tr>").append(row.within("trPr"))
            val next = HashSet<Int>()
            val ownLines = r.borders.inside() != lines
            val ownSpace = r.margins.inside() != space
            var left = r.left
            r.cells.forEachIndexed { ci, c ->
                val from = column(left)
                val to = column(c.right)
                val cell = Props.cell().also { it.putAll(c.props) }
                cell.set("tcW", "w" to c.right - left, "type" to "dxa")
                if (to - from > 1) cell.set("gridSpan", "val" to to - from)
                when {
                    c.down == OldCell.Down.NEXT && from in open -> { cell.set("vMerge"); next += from }
                    c.down != OldCell.Down.ALONE -> { cell.set("vMerge", "val" to "restart"); next += from }
                }
                val borders = Props.sides()
                if (ownLines) for ((side, inner, outer) in listOf(
                    Triple("top", "insideH", ri == 0), Triple("bottom", "insideH", ri == rows.size - 1),
                    Triple("left", "insideV", ci == 0), Triple("right", "insideV", ci == r.cells.size - 1),
                )) borders.like(side, r.borders, if (outer) side else inner)
                borders.putAll(c.borders)
                cell.content("tcBorders", borders.inside())
                val margins = Props.sides()
                if (ownSpace) margins.putAll(r.margins)
                margins.putAll(c.margins)
                cell.content("tcMar", margins.inside())
                out.append("<w:tc>").append(cell.within("tcPr")).append(c.content.ifEmpty { "<w:p/>" }).append("</w:tc>")
                left = c.right
            }
            open = next
            out.append("</w:tr>")
        }
        out.append("</w:tbl>")
    }

    /** Gives [side] the line that [from] has at [name], or says that there is none. */
    private fun Props.like(side: String, from: Props, name: String) {
        if (name !in from) return set(side, "val" to "nil")
        set(side, *listOf("val", "sz", "space", "color", "shadow", "frame").map { it to from[name, it] }.toTypedArray())
    }

    /** Cells that were joined to the one on their left go into it, and every cell gets some width. */
    private fun tidy(r: OldRow) {
        if (r.cells.isEmpty()) r.cells += OldCell(r.left + 1440)
        val kept = ArrayList<OldCell>()
        for (c in r.cells) {
            val last = kept.lastOrNull()
            if (c.joined && last != null) {
                last.right = maxOf(last.right, c.right)
                if ("right" in c.borders) last.borders.like("right", c.borders, "right")
            } else kept += c
        }
        r.cells.clear()
        r.cells += kept
        var left = r.left
        for (c in r.cells) { if (c.right <= left) c.right = left + 1; left = c.right }
    }

    /** All places where a cell of any row begins or ends. Rows drawn by hand miss each other by a hair, which must not make columns. */
    private fun columns(rows: List<OldRow>): List<Int> {
        val all = java.util.TreeSet<Int>()
        for (r in rows) { all += r.left; for (c in r.cells) all += c.right }
        val near = ArrayList<Int>()
        for (x in all) if (near.isEmpty() || x - near.last() > CLOSE) near += x
        fun column(x: Int) = near.binarySearch(x).let { if (it >= 0) it else -it - 2 }
        val lost = rows.any { r -> var left = r.left; r.cells.any { c -> (column(left) == column(c.right)).also { left = c.right } } }
        return if (lost) all.toList() else near
    }
}
