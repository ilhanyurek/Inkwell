package com.office.core.pptx

import com.office.core.drawing.Fill
import com.office.core.drawing.LookReader
import com.office.core.drawing.Palette
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.Stroke
import com.office.core.drawing.yes
import com.office.core.sheet.NumberFormat
import com.office.core.xml.XmlElement
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** A chart with everything needed to draw it. */
class SlideChart(
    val groups: List<Group>,
    val categories: List<String>,
    val title: SlideParagraph?,
    /** The side the names of the series stand at: "r", "l", "t", "b" or "tr"; null without them. */
    val legend: String?,
    val legendText: SlideRun,
    val categoryAxis: Axis,
    val valueAxis: Axis,
    /** The axis at the right, for groups that are [Group.second]. */
    val secondAxis: Axis?,
    val outside: ShapeLook,
    val inside: Fill?,
) {
    enum class Kind { COLUMN, BAR, LINE, AREA, PIE, RING, POINTS, RADAR }
    enum class Stack { NONE, SUM, SHARE }

    class Axis(
        val shown: Boolean, val text: SlideRun, val least: Double?, val most: Double?, val step: Double?, val grid: Stroke?, val line: Stroke?,
        val format: String?, val reversed: Boolean, val title: SlideParagraph?, val labels: Boolean = true,
    )

    class Labels(val value: Boolean, val category: Boolean, val share: Boolean, val series: Boolean, val text: SlideRun, val format: String?, val place: String?, val separator: String)

    class Series(
        val name: String, val values: List<Double?>, /** Where the points stand, in a chart of points. */ val across: List<Double?>?,
        val fill: Fill?, val stroke: Stroke?, /** Bars or slices with a look of their own. */ val points: Map<Int, Fill>,
        val marker: Boolean, val smooth: Boolean, val labels: Labels?, val markerFill: Fill? = null,
        /** How the file writes the values. */
        val format: String? = null,
    )

    class Group(
        val kind: Kind, val stack: Stack, val series: List<Series>, /** Space between the bars as a share of their width. */ val gap: Float, /** How far bars lie over each other, from -1 to 1. */ val overlap: Float,
        val hole: Float, val start: Float, val second: Boolean,
    ) {
        val round: Boolean get() = kind == Kind.PIE || kind == Kind.RING
    }

    /** The first and last number of an axis and the step between its lines. */
    class Scale(val from: Double, val to: Double, val step: Double) {
        fun share(v: Double): Double = (v - from) / (to - from)
        val steps: List<Double> get() = (0..((to - from) / step + 0.01).toInt().coerceIn(0, 60)).map { from + it * step }
    }

    /** What the values of the groups at one axis need when there is room for [most] steps. */
    fun scale(second: Boolean, most: Int = 6): Scale {
        val here = groups.filter { it.second == second && !it.round }
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        fun see(v: Double) { if (v.isFinite()) { lo = min(lo, v); hi = max(hi, v) } }
        for (g in here) {
            if (g.stack == Stack.NONE) g.series.forEach { s -> s.values.forEach { it?.let(::see) } }
            else for (i in 0 until (g.series.maxOfOrNull { it.values.size } ?: 0)) {
                val all = g.series.mapNotNull { it.values.getOrNull(i) }
                val sum = if (g.stack == Stack.SHARE) all.sumOf { abs(it) }.takeIf { it > 0 } ?: 1.0 else 1.0
                see(all.filter { it > 0 }.sum() / sum)
                see(all.filter { it < 0 }.sum() / sum)
            }
        }
        return scale(lo, hi, if (second) secondAxis ?: valueAxis else valueAxis, here.any { it.kind != Kind.POINTS }, most)
    }

    /** The scale of the lower axis in a chart of points. */
    fun acrossScale(most: Int = 6): Scale {
        val all = groups.flatMap { g -> g.series.flatMap { s -> s.across ?: s.values.indices.map { it + 1.0 } } }.filterNotNull()
        return scale(all.minOrNull() ?: 0.0, all.maxOrNull() ?: 1.0, categoryAxis, false, most)
    }

    private fun scale(least: Double, greatest: Double, axis: Axis, zero: Boolean, most: Int): Scale {
        var lo = if (least > greatest) 0.0 else least
        var hi = if (least > greatest) 1.0 else greatest
        // Values close to each other but far from zero are shown without the way there, as Excel does.
        val near = lo > 0 && (hi - lo) / hi < 0.1667 && !zero || hi < 0 && (hi - lo) / -lo < 0.1667 && !zero
        if (!near) { lo = min(0.0, lo); hi = max(0.0, hi) }
        val room = (hi - lo) * 0.05
        if (axis.least != null) lo = axis.least else if (lo < 0 || near) lo -= room
        if (axis.most != null) hi = axis.most else if (hi > 0 || near) hi += room
        if (hi <= lo) hi = lo + 1
        val step = axis.step?.takeIf { it > 0 && (hi - lo) / it < 60 } ?: run {
            // The finest of 1, 2 and 5 with which the numbers still stand apart from each other.
            val size = 10.0.pow(floor(log10((hi - lo) / 100)))
            generateSequence(size) { it * 10 }.flatMap { sequenceOf(it, it * 2, it * 5) }.first { step -> ceil(hi / step - 1e-9) - floor(lo / step + 1e-9) <= most }
        }
        val shares = groups.any { it.stack == Stack.SHARE } && axis !== categoryAxis
        return Scale(
            axis.least ?: (floor(lo / step + 1e-9) * step), axis.most ?: (ceil(hi / step - 1e-9) * step).let { if (shares) min(1.0, it) else it }, step,
        )
    }

    companion object {
        fun number(v: Double, format: String?): String =
            if (format == null || format.equals("General", true)) {
                val near = Math.round(v * 1e9) / 1e9
                if (near == floor(near) && abs(near) < 1e15) near.toLong().toString() else NumberFormat.format(near, "General")
            } else NumberFormat.format(v, format)
    }
}

/** Reads the part of a file that describes a chart. */
internal class ChartReader(private val looks: LookReader) {
    private val palette: Palette get() = looks.palette
    private val base = SlideRun("", sizePt = 10f, color = palette.named("tx1")?.let { Palette.mix(it, palette.named("bg1") ?: it, 0.35) }, font = palette.theme.minorFont)

    fun chart(root: XmlElement): SlideChart? {
        val chart = root.child("chart") ?: return null
        val plot = chart.child("plotArea") ?: return null
        val all = run(root.child("txPr"), base)
        val axes = plot.elements.filter { it.localName.endsWith("Ax") }.associateBy { it.child("axId")?.attr("val") }
        // The colours of the theme one after the other; behind the sixth they begin again, darker.
        var made = 0
        val plots = plot.elements.filter { it.localName in KINDS }
        val varied = plots.singleOrNull()?.let { g -> g.child("varyColors")?.attr("val").let { it == null && g.localName.contains("ie") || it.yes() } && g.children("ser").size == 1 } == true
        val groups = plots.map { g ->
            val kind = when (g.localName) {
                "barChart", "bar3DChart" -> if (g.child("barDir")?.attr("val") == "bar") SlideChart.Kind.BAR else SlideChart.Kind.COLUMN
                "lineChart", "line3DChart", "stockChart" -> SlideChart.Kind.LINE
                "areaChart", "area3DChart" -> SlideChart.Kind.AREA
                "doughnutChart" -> SlideChart.Kind.RING
                "scatterChart", "bubbleChart" -> SlideChart.Kind.POINTS
                "radarChart" -> SlideChart.Kind.RADAR
                else -> SlideChart.Kind.PIE
            }
            val round = kind == SlideChart.Kind.PIE || kind == SlideChart.Kind.RING
            val onLine = kind == SlideChart.Kind.LINE || kind == SlideChart.Kind.POINTS || kind == SlideChart.Kind.RADAR
            val onlyPoints = g.child("scatterStyle")?.attr("val").let { it == "lineMarker" || it == "marker" || it == null } || g.localName == "bubbleChart"
            val series = g.children("ser").sortedBy { it.child("order")?.attr("val")?.toIntOrNull() ?: 0 }.map { ser ->
                val color = turn(ser.child("idx")?.attr("val")?.toIntOrNull() ?: made)
                made++
                val sp = ser.child("spPr")
                val line = looks.line(sp?.child("ln"))
                val values = numbers(ser.child("val") ?: ser.child("yVal"))
                val across = (ser.child("xVal"))?.let(::numbers)?.takeIf { x -> x.any { it != null } }
                val own = ser.children("dPt").mapNotNull { d -> looks.fill(d.child("spPr"))?.let { (d.child("idx")?.attr("val")?.toIntOrNull() ?: 0) to it } }.toMap()
                val count = max(values.size, 1)
                val points = if (round || varied && !onLine) (0 until count).associateWith { own[it] ?: Fill.Solid(turn(it, count)) } else own
                val marker = ser.child("marker")
                SlideChart.Series(
                    name = name(ser.child("tx")), values = values, across = across,
                    fill = looks.fill(sp) ?: Fill.Solid(color),
                    stroke = if (onLine) (line?.over(LookReader.Line(2.25f, Fill.Solid(color))) ?: LookReader.Line(2.25f, Fill.Solid(color)).takeIf { !(kind == SlideChart.Kind.POINTS && onlyPoints && line == null && g.child("scatterStyle")?.attr("val") == "marker") && g.localName != "bubbleChart" })?.stroke()
                    else line?.stroke(),
                    points = points,
                    marker = onLine && marker?.child("symbol")?.attr("val").let { it != "none" && (it != null || kind == SlideChart.Kind.POINTS || g.child("marker")?.attr("val").yes()) },
                    smooth = ser.child("smooth")?.let { it.attr("val") == null || it.attr("val").yes() } == true,
                    labels = labels(ser.child("dLbls"), all) ?: labels(g.child("dLbls"), all),
                    format = cache(ser.child("val") ?: ser.child("yVal"))?.child("formatCode")?.text(),
                    markerFill = looks.fill(marker?.child("spPr"))?.takeIf { it != Fill.None } ?: looks.line(marker?.path("spPr", "ln"))?.fill?.takeIf { it != Fill.None },
                )
            }
            val mine = g.children("axId").mapNotNull { axes[it.attr("val")] }
            SlideChart.Group(
                kind,
                when (g.child("grouping")?.attr("val")) { "stacked" -> SlideChart.Stack.SUM; "percentStacked" -> SlideChart.Stack.SHARE; else -> SlideChart.Stack.NONE },
                series, (g.child("gapWidth")?.attr("val")?.removeSuffix("%")?.toFloatOrNull() ?: 150f) / 100f, (g.child("overlap")?.attr("val")?.removeSuffix("%")?.toFloatOrNull() ?: 0f) / 100f,
                (g.child("holeSize")?.attr("val")?.removeSuffix("%")?.toFloatOrNull() ?: 50f) / 100f, g.child("firstSliceAng")?.attr("val")?.toFloatOrNull() ?: 0f,
                second = mine.any { it.localName == "valAx" && it.child("crosses")?.attr("val") == "max" && plots.size > 1 },
            )
        }.filter { it.series.isNotEmpty() }
        if (groups.isEmpty()) return null
        val values = axes.values.filter { it.localName == "valAx" }
        val points = groups.any { it.kind == SlideChart.Kind.POINTS }
        val across = if (points) values.firstOrNull { it.child("axPos")?.attr("val") in setOf("b", "t") } else axes.values.firstOrNull { it.localName != "valAx" }
        val upright = values.filter { it !== across }
        val second = if (groups.any { it.second }) upright.firstOrNull { it.child("crosses")?.attr("val") == "max" } else null
        val main = upright.firstOrNull { it !== second }
        val cat = groups.asSequence().flatMap { g -> plots.asSequence().flatMap { it.children("ser") } }.firstNotNullOfOrNull { it.child("cat") }
        val title = chart.child("title")?.let { t -> title(t, all, (all.sizePt ?: 10f) * 1.4f) }
            ?: if (chart.child("title") != null && groups.sumOf { it.series.size } == 1 && !chart.child("autoTitleDeleted")?.attr("val").yes())
                groups[0].series[0].name.takeIf { it.isNotBlank() }?.let { SlideParagraph(listOf(run(chart.child("title")?.child("txPr"), all.copy(sizePt = (all.sizePt ?: 10f) * 1.4f)).copy(text = it)), alignment = com.office.core.text.Alignment.CENTER) } else null
        val space = root.child("spPr")
        return SlideChart(
            groups, texts(cat), title,
            chart.child("legend")?.let { it.child("legendPos")?.attr("val") ?: "r" }, run(chart.child("legend")?.child("txPr"), all),
            axis(across, all), axis(main, all), second?.let { axis(it, all) },
            ShapeLook(fill = looks.fill(space)?.takeIf { it != Fill.None }, stroke = looks.line(space?.child("ln"))?.stroke()), looks.fill(plot.child("spPr"))?.takeIf { it != Fill.None },
        )
    }

    private fun turn(i: Int, count: Int = 0): Long {
        val color = palette.named("accent${i.mod(6) + 1}") ?: 0xFF4472C4
        return when ((i / 6) % 4) { 0 -> color; 1 -> Palette.mix(color, 0xFF000000, 0.4); 2 -> Palette.mix(color, 0xFFFFFFFF, 0.4); else -> Palette.mix(color, 0xFF000000, 0.2) }
    }

    /** The look of text that a `txPr` asks for, on top of [base]. */
    private fun run(pr: XmlElement?, base: SlideRun): SlideRun {
        val r = RunProps.of(pr?.descendants("defRPr")?.firstOrNull() ?: return base, palette)
        return base.copy(sizePt = r.size ?: base.sizePt, bold = r.bold ?: base.bold, italic = r.italic ?: base.italic, color = r.color ?: base.color, font = r.font ?: base.font)
    }

    private fun title(el: XmlElement, all: SlideRun, size: Float): SlideParagraph? {
        val rich = el.path("tx", "rich")
        val base = run(rich ?: el.child("txPr"), all.copy(sizePt = size))
        val runs = rich?.children("p").orEmpty().flatMapIndexed { i, p ->
            val here = run(p.child("pPr")?.let { XmlElement("x", emptyMap(), listOf(it)) }, base)
            (if (i > 0) listOf(here.copy(text = "\n")) else emptyList()) + p.children("r").map { r ->
                val own = RunProps.of(r.child("rPr"), palette)
                here.copy(text = r.child("t")?.text().orEmpty(), sizePt = own.size ?: here.sizePt, bold = own.bold ?: here.bold, italic = own.italic ?: here.italic, color = own.color ?: here.color, font = own.font ?: here.font)
            }
        }.ifEmpty { texts(el.child("tx")).filter { it.isNotEmpty() }.map { base.copy(text = it) } }
        return if (runs.all { it.text.isBlank() }) null else SlideParagraph(runs, alignment = com.office.core.text.Alignment.CENTER)
    }

    private fun axis(el: XmlElement?, all: SlideRun): SlideChart.Axis {
        val scaling = el?.child("scaling")
        fun number(e: XmlElement?, n: String) = e?.child(n)?.attr("val")?.toDoubleOrNull()
        val gray = Fill.Solid(0xFFD9D9D9)
        val own = looks.line(el?.path("spPr", "ln"))
        return SlideChart.Axis(
            shown = el != null && !el.child("delete")?.attr("val").yes(), text = run(el?.child("txPr"), all),
            least = number(scaling, "min"), most = number(scaling, "max"), step = number(el, "majorUnit"),
            grid = el?.child("majorGridlines")?.let { g -> (looks.line(g.path("spPr", "ln")) ?: LookReader.Line()).over(LookReader.Line(0.75f, gray)).stroke() },
            line = (own ?: LookReader.Line()).over(LookReader.Line(0.75f, Fill.Solid(0xFFBFBFBF))).stroke(),
            format = el?.child("numFmt")?.attr("formatCode"), reversed = scaling?.child("orientation")?.attr("val") == "maxMin",
            title = el?.child("title")?.let { title(it, all, all.sizePt ?: 10f) },
            labels = el?.child("tickLblPos")?.attr("val") != "none",
        )
    }

    private fun labels(el: XmlElement?, all: SlideRun): SlideChart.Labels? {
        if (el == null || el.child("delete")?.attr("val").yes()) return null
        fun on(n: String) = el.child(n)?.attr("val").yes()
        val l = SlideChart.Labels(
            on("showVal"), on("showCatName"), on("showPercent"), on("showSerName"), run(el.child("txPr"), all), el.child("numFmt")?.takeIf { !it.attr("sourceLinked").yes() }?.attr("formatCode"),
            el.child("dLblPos")?.attr("val"), el.child("separator")?.text() ?: ", ",
        )
        return l.takeIf { it.value || it.category || it.share || it.series }
    }

    private fun name(tx: XmlElement?): String = tx?.descendants("v")?.joinToString(" ") { it.text() } ?: ""

    private fun cache(el: XmlElement?): XmlElement? = listOf("numCache", "strCache", "numLit", "strLit").firstNotNullOfOrNull { el?.descendants(it)?.firstOrNull() }

    private fun count(c: XmlElement, points: List<XmlElement>): Int = max(c.child("ptCount")?.attr("val")?.toIntOrNull() ?: 0, (points.maxOfOrNull { it.attr("idx")?.toIntOrNull() ?: 0 } ?: -1) + 1).coerceAtMost(20000)

    private fun numbers(el: XmlElement?): List<Double?> {
        val c = cache(el) ?: return emptyList()
        val points = c.children("pt")
        val out = arrayOfNulls<Double>(count(c, points))
        for (p in points) out[p.attr("idx")?.toIntOrNull() ?: 0] = p.child("v")?.text()?.trim()?.toDoubleOrNull()
        return out.toList()
    }

    private fun texts(el: XmlElement?): List<String> {
        // Names in several rows: the innermost is the one next to the axis.
        el?.descendants("multiLvlStrCache")?.firstOrNull()?.let { m ->
            val points = m.children("lvl").firstOrNull()?.children("pt").orEmpty()
            val out = Array(count(m, points)) { "" }
            for (p in points) out[p.attr("idx")?.toIntOrNull() ?: 0] = p.child("v")?.text().orEmpty()
            return out.toList()
        }
        val c = cache(el) ?: return emptyList()
        val format = c.child("formatCode")?.text()
        val points = c.children("pt")
        val out = Array(count(c, points)) { "" }
        for (p in points) {
            val v = p.child("v")?.text().orEmpty()
            val n = if (c.localName.startsWith("num")) v.toDoubleOrNull() else null
            out[p.attr("idx")?.toIntOrNull() ?: 0] = if (n != null) SlideChart.number(n, p.attr("formatCode") ?: format) else v
        }
        return out.toList()
    }

    private companion object {
        val KINDS = setOf(
            "barChart", "bar3DChart", "lineChart", "line3DChart", "stockChart", "areaChart", "area3DChart", "pieChart", "pie3DChart", "ofPieChart", "doughnutChart",
            "scatterChart", "bubbleChart", "radarChart",
        )
    }
}
