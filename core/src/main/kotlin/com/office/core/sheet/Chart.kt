package com.office.core.sheet

enum class ChartType { COLUMN, BAR, LINE, AREA, PIE, DOUGHNUT, SCATTER }

/** A range a chart reads from, e.g. `Budget!$B$2:$B$7`. */
data class ChartRef(val sheet: String?, val from: CellRef, val to: CellRef) {
    val cells: List<CellRef>
        get() = (minOf(from.row, to.row)..maxOf(from.row, to.row)).flatMap { r ->
            (minOf(from.col, to.col)..maxOf(from.col, to.col)).map { c -> CellRef(r, c) }
        }

    /** After rows or columns of the sheet [name] changed; [home] tells that the chart is on that sheet. Null when the cells are gone. */
    fun edited(name: String, home: Boolean, edit: StructureEdit): ChartRef? {
        if (if (sheet == null) !home else !sheet.equals(name, ignoreCase = true)) return this
        val area = CellArea(minOf(from.row, to.row), minOf(from.col, to.col), maxOf(from.row, to.row), maxOf(from.col, to.col))
        return edit.map(area)?.let { copy(from = CellRef(it.top, it.left), to = CellRef(it.bottom, it.right)) }
    }

    companion object {
        fun parse(formula: String?): ChartRef? {
            val f = formula?.trim()?.removePrefix("=")?.removePrefix("(")?.removeSuffix(")") ?: return null
            if (f.contains(',')) return null
            val bang = f.lastIndexOf('!')
            val sheet = if (bang > 0) f.substring(0, bang).removeSurrounding("'").replace("''", "'") else null
            val range = if (bang >= 0) f.substring(bang + 1) else f
            val parts = range.split(':')
            val from = CellRef.parse(parts[0]) ?: return null
            val to = if (parts.size > 1) CellRef.parse(parts[1]) ?: return null else from
            return ChartRef(sheet, from, to)
        }
    }
}

data class ChartSeries(
    val name: String,
    val nameRef: ChartRef?,
    val values: ChartRef?,
    /** Values cached in the file, used when the range cannot be read. */
    val cachedValues: List<Double?>,
)

data class ChartSpec(
    val type: ChartType,
    val title: String,
    val series: List<ChartSeries>,
    val categories: ChartRef?,
    val cachedCategories: List<String>,
    /** Top-left cell the chart is anchored to. */
    val anchor: CellRef?,
) {
    fun edited(sheet: String, home: Boolean, edit: StructureEdit): ChartSpec = copy(
        series = series.map { it.copy(nameRef = it.nameRef?.edited(sheet, home, edit), values = it.values?.edited(sheet, home, edit)) },
        categories = categories?.edited(sheet, home, edit),
        anchor = if (home) anchor?.let { edit.map(it) ?: it } else anchor,
    )

    fun renamed(old: String, new: String): ChartSpec {
        fun ChartRef.renamed() = if (sheet.equals(old, ignoreCase = true)) copy(sheet = new) else this
        return copy(series = series.map { it.copy(nameRef = it.nameRef?.renamed(), values = it.values?.renamed()) }, categories = categories?.renamed())
    }
}
