package com.office.core.odf

import com.office.core.sheet.CellRef
import com.office.core.sheet.ChartRef
import com.office.core.sheet.ChartSeries
import com.office.core.sheet.ChartSpec
import com.office.core.sheet.ChartType
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage

/** Reads the charts of an OpenDocument sheet; each is a small document of its own in the package. */
internal object OdsCharts {

    fun read(pkg: ZipPackage, table: XmlElement): List<ChartSpec> = table.descendants("object").mapNotNull { o ->
        val path = o.attr("xlink:href")?.removePrefix("./")?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        runCatching { pkg.xml("$path/content.xml")?.let(::chart) }.getOrNull()
    }.toList()

    private fun chart(content: XmlElement): ChartSpec? {
        val chart = content.child("body")?.child("chart")?.child("chart") ?: return null
        val plot = chart.child("plot-area") ?: return null
        val look = content.child("automatic-styles")?.elements?.firstOrNull { it.attr("style:name") == plot.attr("chart:style-name") }?.child("chart-properties")
        val type = when (chart.attr("chart:class")?.substringAfter(':')) {
            "bar" -> if (look?.attr("chart:vertical") == "true") ChartType.BAR else ChartType.COLUMN
            "line" -> ChartType.LINE
            "area" -> ChartType.AREA
            "circle" -> ChartType.PIE
            "ring" -> ChartType.DOUGHNUT
            "scatter" -> ChartType.SCATTER
            else -> return null
        }
        val own = ownData(chart)
        val series = plot.children("series").map { s ->
            val name = ref(s.attr("chart:label-cell-address"))
            val values = ref(s.attr("chart:values-cell-range-address"))
            ChartSeries(
                name = name?.takeUnless(::onSheet)?.cells?.firstOrNull()?.let(own::get).orEmpty(),
                nameRef = name?.takeIf(::onSheet),
                values = values?.takeIf(::onSheet),
                cachedValues = values?.takeUnless(::onSheet)?.cells?.map { own[it]?.toDoubleOrNull() }.orEmpty(),
            )
        }
        if (series.isEmpty()) return null
        val categories = ref(plot.descendants("categories").firstOrNull()?.attr("table:cell-range-address") ?: plot.children("series").first().child("domain")?.attr("table:cell-range-address"))
        return ChartSpec(
            type = type,
            title = chart.child("title")?.descendants("p")?.joinToString(" ") { it.text() }.orEmpty(),
            series = series,
            categories = categories?.takeIf(::onSheet),
            cachedCategories = categories?.takeUnless(::onSheet)?.cells?.map { own[it].orEmpty() }.orEmpty(),
            anchor = null,
        )
    }

    private fun ref(address: String?): ChartRef? = address?.let(OdfFormula::address)?.let(ChartRef::parse)?.takeIf { it.to.row - it.from.row < 100_000 && it.to.col - it.from.col < 1000 }

    private fun onSheet(ref: ChartRef) = ref.sheet != OWN

    /** The numbers and names the chart carries itself, by the cell of its own table. */
    private fun ownData(chart: XmlElement): Map<CellRef, String> {
        val out = HashMap<CellRef, String>()
        val table = chart.children("table").firstOrNull { it.attr("table:name") == OWN } ?: return out
        table.descendants("table-row").forEachIndexed { r, row ->
            row.elements.filter { it.localName == "table-cell" }.forEachIndexed { c, cell ->
                (cell.attr("office:value") ?: cell.descendants("p").joinToString(" ") { it.text() }).takeIf { it.isNotEmpty() }?.let { out[CellRef(r, c)] = it }
            }
        }
        return out
    }

    private const val OWN = "local-table"
}
