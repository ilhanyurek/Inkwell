package com.office.core.sheet

/** Rows or columns that were inserted before [at] (positive [count]) or removed from [at] on (negative [count]). */
data class StructureEdit(val rows: Boolean, val at: Int, val count: Int) {

    private val limit get() = if (rows) com.office.core.formula.MAX_ROWS else com.office.core.formula.MAX_COLS

    /** Where row or column [index] is afterwards; null when it is gone. */
    fun map(index: Int): Int? = when {
        index < at -> index
        count >= 0 -> (index + count).takeIf { it < limit }
        index < at - count -> null
        else -> index + count
    }

    fun map(ref: CellRef): CellRef? =
        if (rows) map(ref.row)?.let { if (it == ref.row) ref else CellRef(it, ref.col) }
        else map(ref.col)?.let { if (it == ref.col) ref else CellRef(ref.row, it) }

    /** What is left of [from]..[to]; null when nothing is. */
    fun map(from: Int, to: Int): IntRange? {
        val first: Int
        val last: Int
        if (count >= 0) {
            first = map(from) ?: return null
            last = map(to) ?: (limit - 1)
        } else {
            val gone = at until at - count
            first = if (from in gone) at else map(from) ?: return null
            last = if (to in gone) at - 1 else map(to) ?: return null
        }
        return if (first > last) null else first..last
    }

    fun map(area: CellArea): CellArea? =
        if (rows) map(area.top, area.bottom)?.let { CellArea(it.first, area.left, it.last, area.right) }
        else map(area.left, area.right)?.let { CellArea(area.top, it.first, area.bottom, it.last) }
}

/** A block of cells, from the top left to the bottom right one. */
data class CellArea(val top: Int, val left: Int, val bottom: Int, val right: Int) {

    val isCell get() = top == bottom && left == right
    val rows get() = bottom - top + 1
    val cols get() = right - left + 1

    operator fun contains(ref: CellRef) = ref.row in top..bottom && ref.col in left..right

    fun overlaps(o: CellArea) = top <= o.bottom && o.top <= bottom && left <= o.right && o.left <= right

    override fun toString() = if (isCell) CellRef(top, left).toString() else "${CellRef(top, left)}:${CellRef(bottom, right)}"

    companion object {
        /** `A1`, `$B$2:C9`, `A:C` or `2:5`; null for anything else. */
        fun parse(text: String): CellArea? {
            val parts = text.trim().split(':')
            if (parts.size > 2) return null
            val a = com.office.core.formula.RefPart.parse(parts[0]) ?: return null
            val b = if (parts.size == 2) com.office.core.formula.RefPart.parse(parts[1]) ?: return null else a
            if ((a.row < 0) != (b.row < 0) || (a.col < 0) != (b.col < 0)) return null
            if (parts.size == 1 && !a.isCell) return null
            return CellArea(
                top = if (a.row < 0) 0 else minOf(a.row, b.row),
                left = if (a.col < 0) 0 else minOf(a.col, b.col),
                bottom = if (a.row < 0) com.office.core.formula.MAX_ROWS - 1 else maxOf(a.row, b.row),
                right = if (a.col < 0) com.office.core.formula.MAX_COLS - 1 else maxOf(a.col, b.col),
            )
        }
    }
}
