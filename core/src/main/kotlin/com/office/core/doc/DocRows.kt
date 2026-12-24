package com.office.core.doc

import com.office.core.doc.DocProps.Companion.line
import com.office.core.doc.DocProps.Companion.oldShade
import com.office.core.doc.DocProps.Companion.shade
import com.office.core.ole.Bin
import com.office.core.word.OldCell
import com.office.core.word.OldRow
import com.office.core.word.Props

/** Reads what the paragraph behind a row of a table says about the row. */
internal object DocRows {
    fun row(list: List<Sprms>): OldRow {
        val r = OldRow()
        var gap = 0
        var left: Int? = null
        var ownRoom = false
        val place = LinkedHashMap<String, Any>()
        for (s in list) {
            val b = s.b
            s.each { op, at, size ->
                fun cells(from: Int = b.u8(at), until: Int = b.u8(at + 1)) = r.cells.subList(from.coerceIn(0, r.cells.size), until.coerceIn(from.coerceIn(0, r.cells.size), r.cells.size))
                when (op) {
                    Sprms.TABLE -> define(r, b, at, size)
                    0x9601 -> left = b.i16(at)
                    0x9602 -> gap = b.i16(at)
                    0x5400, 0x548A -> when (b.u16(at)) { 1 -> r.table.set("jc", "val" to "center"); 2 -> r.table.set("jc", "val" to "right"); else -> r.table.drop("jc") }
                    0x3403, 0x3466 -> r.row.switch("cantSplit", b.u8(at) != 0)
                    0x3404 -> r.row.switch("tblHeader", b.u8(at) != 0)
                    0x9407 -> b.i16(at).let { h -> if (h == 0) r.row.drop("trHeight") else r.row.set("trHeight", "val" to kotlin.math.abs(h), "hRule" to if (h < 0) "exact" else "atLeast") }
                    0x560B, 0x5664 -> if (b.u16(at) != 0) r.table.set("bidiVisual") else r.table.drop("bidiVisual")
                    0x3615 -> r.table.set("tblLayout", "type" to if (b.u8(at) != 0) "autofit" else "fixed")
                    0xF614 -> when (b.u8(at)) { 2 -> r.table.set("tblW", "w" to b.i16(at + 1), "type" to "pct"); 3 -> r.table.set("tblW", "w" to b.i16(at + 1), "type" to "dxa") }
                    0xD605 -> for (i in SIDES.indices) if ((i + 1) * 4 <= size) r.borders.line(SIDES[i], b, at + i * 4, false)
                    0xD613 -> for (i in SIDES.indices) if ((i + 1) * 8 <= size) r.borders.line(SIDES[i], b, at + i * 8, true)
                    0xD609 -> r.cells.forEachIndexed { i, c -> if (i * 2 + 2 <= size) c.props.oldShade(b.u16(at + i * 2)) }
                    0xD612, 0xD616, 0xD60C -> {
                        val first = when (op) { 0xD612 -> 0; 0xD616 -> 22; else -> 44 }
                        for (i in 0 until size / 10) r.cells.getOrNull(first + i)?.props?.shade(b, at + i * 10)
                    }
                    0xD62D -> if (size >= 12) for (c in cells()) c.props.shade(b, at + 2)
                    0x7627 -> for (c in cells()) c.props.oldShade(b.u16(at + 2))
                    0xD620 -> if (size >= 7) for (c in cells()) sides(b.u8(at + 2)) { c.line(it, b, at + 3, false) }
                    0xD62F -> if (size >= 11) for (c in cells()) sides(b.u8(at + 2)) { c.line(it, b, at + 3, true) }
                    0xD61A, 0xD61B, 0xD61C, 0xD61D -> {
                        val side = SIDES[op - 0xD61A]
                        r.cells.forEachIndexed { i, c ->
                            if (i * 4 + 4 <= size && side in c.borders && c.borders[side] != "nil") c.borders.add(side, "color" to DocProps.color(b, at + i * 4))
                        }
                    }
                    0xD62B -> r.cells.getOrNull(b.u8(at))?.let { c -> c.down = when (b.u8(at + 1)) { 1 -> OldCell.Down.NEXT; 3 -> OldCell.Down.FIRST; else -> OldCell.Down.ALONE } }
                    0xD62C -> for (c in cells()) c.align(b.u8(at + 2))
                    0x7629 -> for (c in cells()) DocProps.flow(b.u16(at + 2)).let { if (it == null) c.props.drop("textDirection") else c.props.set("textDirection", "val" to it) }
                    0xD639 -> for (c in cells()) c.props.switch("noWrap", b.u8(at + 2) != 0)
                    0xD634 -> if (b.u8(at + 3) == 3) { ownRoom = true; sides(b.u8(at + 2)) { r.margins.set(it, "w" to b.i16(at + 4), "type" to "dxa") } }
                    0xD632 -> if (b.u8(at + 3) == 3) for (c in cells()) sides(b.u8(at + 2)) { c.margins.set(it, "w" to b.i16(at + 4), "type" to "dxa") }
                    0xD633 -> if (b.u8(at + 3) == 3 && b.i16(at + 4) > 0) r.table.set("tblCellSpacing", "w" to b.i16(at + 4), "type" to "dxa")
                    0x7623 -> { // Another width for some columns.
                        val wide = b.i16(at + 2)
                        var x = r.left
                        var moved = 0
                        r.cells.forEachIndexed { i, c ->
                            val old = c.right - x
                            x = c.right
                            if (i in b.u8(at) until b.u8(at + 1)) moved += wide - old
                            c.right += moved
                        }
                    }
                    0x5624 -> cells().let { c -> for (i in 1 until c.size) c[i].joined = true }
                    0x5625 -> for (c in cells()) c.joined = false
                    0x5622 -> cells().let { gone -> val wide = gone.lastOrNull()?.right?.minus(r.cells.getOrNull(b.u8(at) - 1)?.right ?: r.left) ?: 0; gone.clear(); for (c in r.cells.drop(b.u8(at))) c.right -= wide }
                    0x360D -> { place["vertAnchor"] = when (b.u8(at) ushr 4 and 3) { 0 -> "margin"; 1 -> "page"; else -> "text" }; place["horzAnchor"] = when (b.u8(at) ushr 6 and 3) { 1 -> "margin"; 2 -> "page"; else -> "text" } }
                    0x940E -> when (val x = b.i16(at)) { 0 -> Unit; -4 -> place["tblpXSpec"] = "center"; -8 -> place["tblpXSpec"] = "right"; -12 -> place["tblpXSpec"] = "inside"; -16 -> place["tblpXSpec"] = "outside"; else -> place["tblpX"] = x }
                    0x940F -> when (val y = b.i16(at)) { 0 -> Unit; -4 -> place["tblpYSpec"] = "top"; -8 -> place["tblpYSpec"] = "center"; -12 -> place["tblpYSpec"] = "bottom"; -16 -> place["tblpYSpec"] = "inside"; -20 -> place["tblpYSpec"] = "outside"; else -> place["tblpY"] = y }
                    0x9410 -> place["leftFromText"] = b.i16(at)
                    0x9411 -> place["topFromText"] = b.i16(at)
                    0x941E -> place["rightFromText"] = b.i16(at)
                    0x941F -> place["bottomFromText"] = b.i16(at)
                }
            }
        }
        // The place that is said on its own counts, for the text in the first cell.
        left?.let { x -> val by = x - (r.left + gap); if (r.cells.isNotEmpty()) { r.left += by; for (c in r.cells) c.right += by } }
        for (side in listOf("left", "right")) if (!ownRoom || side !in r.margins) r.margins.set(side, "w" to gap, "type" to "dxa")
        if (place.keys.any { it != "leftFromText" && it != "rightFromText" && it != "topFromText" && it != "bottomFromText" }) r.table.set("tblpPr", *place.map { it.key to it.value }.toTypedArray())
        return r
    }

    /** The cells of a row: first the places where they end, then what is said about each. */
    private fun define(r: OldRow, b: Bin, at: Int, size: Int) {
        val count = b.u8(at)
        if (count == 0 || 1 + (count + 1) * 2 > size) return
        r.cells.clear()
        r.left = b.i16(at + 1)
        for (i in 0 until count) {
            val c = OldCell(b.i16(at + 3 + i * 2))
            r.cells += c
            val p = at + 1 + (count + 1) * 2 + i * 20
            if (p + 20 > at + size) continue
            val bits = b.u16(p)
            c.joined = bits and 2 != 0
            c.down = if (bits and 0x40 != 0) OldCell.Down.FIRST else if (bits and 0x20 != 0) OldCell.Down.NEXT else OldCell.Down.ALONE
            c.align(bits ushr 7 and 3)
            DocProps.flow(bits ushr 2 and 7)?.let { c.props.set("textDirection", "val" to it) }
            if (bits and 0x2000 != 0) c.props.set("noWrap")
            for (k in 0 until 4) c.line(SIDES[k], b, p + 4 + k * 4, false)
        }
    }

    private fun OldCell.align(v: Int) { if (v == 0) props.drop("vAlign") else props.set("vAlign", "val" to if (v == 1) "center" else "bottom") }

    /** A line of a cell; one of no kind leaves it to the lines of the table. */
    private fun OldCell.line(side: String, b: Bin, at: Int, long: Boolean) { if (b.u8(if (long) at + 5 else at + 1) == 0) borders.drop(side) else borders.line(side, b, at, long) }

    private inline fun sides(bits: Int, f: (String) -> Unit) { for (i in 0 until 4) if (bits and (1 shl i) != 0) f(SIDES[i]) }

    private val SIDES = listOf("top", "left", "bottom", "right", "insideH", "insideV")
}
