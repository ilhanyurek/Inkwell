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
    /** The line around the values. */
    val insideLine: Stroke? = null,
    val titleLook: ShapeLook = ShapeLook.NONE,
    val titlePlace: Place = Place.AUTOMATIC,
    val legendPlace: Place = Place.AUTOMATIC,
    val plotPlace: Place = Place.AUTOMATIC,
    /** The values once more in a table below the chart. */
    val table: Table? = null,
) {
    enum class Kind { COLUMN, BAR, LINE, AREA, PIE, RING, POINTS, RADAR }
    enum class Stack { NONE, SUM, SHARE }

    /**
     * Where a part stands, as shares of the whole chart; null where the program finds a place itself. The place of the values is
     * that without the names at the axes when it is [inner]. What lies [over] the values takes no room from them.
     */
    class Place(val x: Float? = null, val y: Float? = null, val width: Float? = null, val height: Float? = null, val inner: Boolean = false, val over: Boolean = false) {
        val whole: Boolean get() = x != null && y != null && width != null && height != null && width > 0f && height > 0f

        companion object { val AUTOMATIC = Place() }
    }

    class Table(val rows: Boolean, val columns: Boolean, val outline: Boolean, val keys: Boolean, val text: SlideRun, val line: Stroke?)

    class Axis(
        val shown: Boolean, val text: SlideRun, val least: Double?, val most: Double?, val step: Double?, val grid: Stroke?, val line: Stroke?,
        val format: String?, val reversed: Boolean, val title: SlideParagraph?, val labels: Boolean = true,
        /** The lines between those of [grid], with the step between them. */ val fine: Stroke? = null, val fineStep: Double? = null,
        /** Short lines at the steps: outside, inside. */ val ticks: Pair<Boolean, Boolean> = false to false,
    )

    class Labels(
        val value: Boolean, val category: Boolean, val share: Boolean, val series: Boolean, val text: SlideRun, val format: String?, val place: String?, val separator: String,
        val look: ShapeLook = ShapeLook.NONE,
        /** Words of its own instead of what is known of the point. */ val words: List<Piece>? = null,
        /** How far it was moved from its place, as shares of the chart. */ val right: Float = 0f, val down: Float = 0f,
        /** Points with labels of their own, or without one. */ val own: Map<Int, Labels?> = emptyMap(),
        /** Labels that were moved away hang on a line. */ val leaders: Boolean = false,
    ) {
        val shown: Boolean get() = value || category || share || series || words != null
    }

    /** Words in a label, or a [field] that shows something of its point. */
    class Piece(val text: String, val field: String? = null)

    class Series(
        val name: String, val values: List<Double?>, /** Where the points stand, in a chart of points. */ val across: List<Double?>?,
        val fill: Fill?, val stroke: Stroke?, /** Bars or slices with a look of their own. */ val points: Map<Int, Fill>,
        val marker: Boolean, val smooth: Boolean, val labels: Labels?, val markerFill: Fill? = null,
        /** How the file writes the values. */
        val format: String? = null,
        /** How far slices stand away from the middle, as shares of the radius; -1 is for all others. */ val apart: Map<Int, Float> = emptyMap(),
        /** Bars or slices with a line of their own, or without one. */ val edges: Map<Int, Stroke?> = emptyMap(),
    ) {
        /** What stands at point [i]. */
        fun label(i: Int): Labels? = labels?.let { if (i in it.own) it.own[i] else it }?.takeIf { it.shown }
    }

    class Group(
        val kind: Kind, val stack: Stack, val series: List<Series>, /** Space between the bars as a share of their width. */ val gap: Float, /** How far bars lie over each other, from -1 to 1. */ val overlap: Float,
        val hole: Float, val start: Float, val second: Boolean,
        /** From how far above a round chart with depth is seen, in degrees. */ val tilt: Float? = null, /** The inside of a net is coloured. */ val filled: Boolean = false,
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
/** [paper] is for charts of Word, which have a ground and a frame when their file says nothing of it. */
internal class ChartReader(private val looks: LookReader, private val paper: Boolean = false) {
    private val palette: Palette get() = looks.palette
    private val base = SlideRun("", sizePt = 10f, color = palette.named("tx1"), font = palette.theme.minorFont)
    /** The column of the gallery of looks: grey, all colours of the theme, or shades of one of them. */
    private var column = 1

    fun chart(root: XmlElement): SlideChart? {
        val chart = root.child("chart") ?: return null
        val plot = chart.child("plotArea") ?: return null
        val all = run(root.child("txPr"), base)
        val axes = plot.elements.filter { it.localName.endsWith("Ax") }.associateBy { it.child("axId")?.attr("val") }
        val style = root.child("style") ?: root.children("AlternateContent").flatMap { it.descendants("style") }.firstOrNull()
        column = ((style?.attr("val")?.toIntOrNull() ?: 2) % 100 - 1).mod(8)
        val count = plot.descendants("ser").mapIndexed { i, ser -> (ser.child("idx")?.attr("val")?.toIntOrNull() ?: i) + 1 }.maxOrNull() ?: 1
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
                val color = turn(ser.child("idx")?.attr("val")?.toIntOrNull() ?: made, count)
                made++
                val sp = ser.child("spPr")
                val line = looks.line(sp?.child("ln"))
                val values = numbers(ser.child("val") ?: ser.child("yVal"))
                val across = (ser.child("xVal"))?.let(::numbers)?.takeIf { x -> x.any { it != null } }
                val own = ser.children("dPt").mapNotNull { d -> looks.fill(d.child("spPr"))?.let { (d.child("idx")?.attr("val")?.toIntOrNull() ?: 0) to it } }.toMap()
                val size = max(values.size, 1)
                val points = if (round || varied && !onLine) (0 until size).associateWith { own[it] ?: looks.fill(sp) ?: Fill.Solid(turn(it, size)) } else own
                val edges = ser.children("dPt").mapNotNull { d -> looks.line(d.path("spPr", "ln"))?.takeIf { it.fill != null }?.let { (d.child("idx")?.attr("val")?.toIntOrNull() ?: 0) to it.stroke() } }.toMap()
                val marker = ser.child("marker")
                SlideChart.Series(
                    name = name(ser.child("tx")), values = values, across = across,
                    fill = looks.fill(sp) ?: Fill.Solid(color),
                    stroke = if (onLine) (line?.over(LookReader.Line(2.25f, Fill.Solid(color))) ?: LookReader.Line(2.25f, Fill.Solid(color)).takeIf { !(kind == SlideChart.Kind.POINTS && onlyPoints && line == null && g.child("scatterStyle")?.attr("val") == "marker") && g.localName != "bubbleChart" })?.stroke()
                    else line?.stroke(),
                    points = points, edges = edges,
                    marker = onLine && marker?.child("symbol")?.attr("val").let { it != "none" && (it != null || kind == SlideChart.Kind.POINTS || g.child("marker")?.attr("val").yes()) },
                    smooth = ser.child("smooth")?.let { it.attr("val") == null || it.attr("val").yes() } == true,
                    labels = labels(ser.child("dLbls") ?: g.child("dLbls"), all, ser),
                    apart = (listOf(-1 to ser) + ser.children("dPt").map { (it.child("idx")?.attr("val")?.toIntOrNull() ?: 0) to it })
                        .mapNotNull { (i, e) -> e.child("explosion")?.attr("val")?.toFloatOrNull()?.let { i to (it / 100).coerceIn(0f, 4f) } }.toMap(),
                    format = cache(ser.child("val") ?: ser.child("yVal"))?.child("formatCode")?.text(),
                    markerFill = looks.fill(marker?.child("spPr"))?.takeIf { it != Fill.None } ?: looks.line(marker?.path("spPr", "ln"))?.fill?.takeIf { it != Fill.None },
                )
            }
            val mine = g.children("axId").mapNotNull { axes[it.attr("val")] }
            SlideChart.Group(
                kind,
                when (g.child("grouping")?.attr("val")) { "stacked" -> SlideChart.Stack.SUM; "percentStacked" -> SlideChart.Stack.SHARE; else -> SlideChart.Stack.NONE },
                series, (g.child("gapWidth")?.attr("val")?.removeSuffix("%")?.toFloatOrNull() ?: 150f) / 100f, (g.child("overlap")?.attr("val")?.removeSuffix("%")?.toFloatOrNull() ?: 0f) / 100f,
                (g.child("holeSize")?.attr("val")?.removeSuffix("%")?.toFloatOrNull() ?: 50f) / 100f, (if (g.localName == "pie3DChart") chart.path("view3D", "rotY") else g.child("firstSliceAng"))?.attr("val")?.toFloatOrNull() ?: 0f,
                second = mine.any { it.localName == "valAx" && it.child("crosses")?.attr("val") == "max" && plots.size > 1 },
                tilt = if (g.localName == "pie3DChart") (chart.path("view3D", "rotX")?.attr("val")?.toFloatOrNull() ?: 30f).coerceIn(10f, 90f) else null,
                filled = g.child("radarStyle")?.attr("val") == "filled",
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
        // A chart of one series has its name as title, also without a word about a title when the file says that it was not taken away.
        val only = groups.singleOrNull()?.series?.singleOrNull()?.name?.takeIf { it.isNotBlank() }
        val large = if (root.child("txPr")?.descendants("defRPr")?.any { it.attr("sz") != null } == true) (all.sizePt ?: 10f) * 1.2f else 18f
        val titled = chart.child("title")
        val title = when {
            titled != null -> title(titled, all, large, only ?: "Chart Title")
            only != null && chart.child("autoTitleDeleted")?.attr("val").let { it != null && !it.yes() } -> title(XmlElement("title", emptyMap(), emptyList()), all, large, only)
            else -> null
        }
        val space = root.child("spPr")
        val legend = chart.child("legend")
        val ground = looks.fill(space) ?: if (paper) palette.named("bg1")?.let { Fill.Solid(it) } else null
        val frame = looks.line(space?.child("ln")).let { if (paper) (it ?: LookReader.Line()).over(LookReader.Line(0.75f, Fill.Solid(0xFFD9D9D9))) else it }
        return SlideChart(
            groups, texts(cat), title,
            legend?.let { it.child("legendPos")?.attr("val") ?: "r" }, run(legend?.child("txPr"), all),
            axis(across, all), axis(main, all), second?.let { axis(it, all) },
            ShapeLook(fill = ground?.takeIf { it != Fill.None }, stroke = frame?.stroke()), looks.fill(plot.child("spPr"))?.takeIf { it != Fill.None },
            looks.line(plot.path("spPr", "ln"))?.stroke(), look(titled), place(titled), place(legend), place(plot), plot.child("dTable")?.let { table(it, all) },
        )
    }

    private fun look(el: XmlElement?) = ShapeLook(fill = looks.fill(el?.child("spPr"))?.takeIf { it != Fill.None }, stroke = looks.line(el?.path("spPr", "ln"))?.stroke())

    private fun place(el: XmlElement?): SlideChart.Place {
        val m = el?.path("layout", "manualLayout")
        fun edge(n: String) = m?.child(n)?.attr("val") == "edge"
        fun share(n: String) = m?.child(n)?.attr("val")?.toFloatOrNull()?.takeIf { it in -1f..2f }
        val x = share("x").takeIf { edge("xMode") }
        val y = share("y").takeIf { edge("yMode") }
        return SlideChart.Place(
            x, y, share("w")?.let { if (edge("wMode")) it - (x ?: 0f) else it }, share("h")?.let { if (edge("hMode")) it - (y ?: 0f) else it },
            m?.child("layoutTarget")?.attr("val") == "inner", el?.child("overlay")?.let { it.attr("val") == null || it.attr("val").yes() } == true,
        )
    }

    private fun table(el: XmlElement, all: SlideRun): SlideChart.Table {
        fun on(n: String) = el.child(n)?.let { it.attr("val") == null || it.attr("val").yes() } == true
        return SlideChart.Table(on("showHorzBorder"), on("showVertBorder"), on("showOutline"), on("showKeys"), run(el.child("txPr"), all), (looks.line(el.path("spPr", "ln")) ?: LookReader.Line()).over(LINE).stroke())
    }

    /** The colour of series [i] of [count]. */
    private fun turn(i: Int, count: Int): Long {
        fun accent(n: Int) = palette.named("accent$n") ?: 0xFF4472C4
        fun between(n: Int, all: Int) = (n + 1f) / (all + 1) * 1.4f - 0.7f
        return when (column) {
            0 -> shade(palette.named("tx1") ?: 0xFF000000, GRAYS[i.mod(GRAYS.size)])
            // Behind the sixth colour they begin again, darker and then lighter.
            1 -> shade(accent(i.mod(6) + 1), if (count > 6) between(i / 6, (count + 5) / 6) else 0f)
            else -> shade(accent(column - 1), between(i, count))
        }
    }

    /** [color] with more light when [by] is above zero and with less when it is below. */
    private fun shade(color: Long, by: Float): Long {
        if (abs(by) < 0.005f) return color
        val change = XmlElement(if (by > 0) "tint" else "shade", mapOf("val" to ((1 - abs(by)) * 100000).toInt().toString()), emptyList())
        return palette.color(XmlElement("srgbClr", mapOf("val" to "%06X".format(color and 0xFFFFFF)), listOf(change))) ?: color
    }

    /** The look of text that a `txPr` asks for, on top of [base]. */
    private fun run(pr: XmlElement?, base: SlideRun): SlideRun {
        val r = RunProps.of(pr?.descendants("defRPr")?.firstOrNull() ?: return base, palette)
        return base.copy(sizePt = r.size ?: base.sizePt, bold = r.bold ?: base.bold, italic = r.italic ?: base.italic, color = r.color ?: base.color, font = r.font ?: base.font)
    }

    /** The words of a title, or [otherwise] where the file leaves them to the program. */
    private fun title(el: XmlElement, all: SlideRun, size: Float, otherwise: String): SlideParagraph? {
        val rich = el.path("tx", "rich")
        val base = run(rich ?: el.child("txPr"), all.copy(sizePt = size, bold = true))
        val runs = rich?.children("p").orEmpty().flatMapIndexed { i, p ->
            val here = run(p.child("pPr")?.let { XmlElement("x", emptyMap(), listOf(it)) }, base)
            (if (i > 0) listOf(here.copy(text = "\n")) else emptyList()) + p.children("r").map { r ->
                val own = RunProps.of(r.child("rPr"), palette)
                here.copy(text = r.child("t")?.text().orEmpty(), sizePt = own.size ?: here.sizePt, bold = own.bold ?: here.bold, italic = own.italic ?: here.italic, color = own.color ?: here.color, font = own.font ?: here.font)
            }
        }.ifEmpty { (if (el.child("tx") == null) listOf(otherwise) else texts(el.child("tx")).filter { it.isNotEmpty() }).map { base.copy(text = it) } }
        return if (runs.all { it.text.isBlank() }) null else SlideParagraph(runs, alignment = com.office.core.text.Alignment.CENTER)
    }

    private fun axis(el: XmlElement?, all: SlideRun): SlideChart.Axis {
        val scaling = el?.child("scaling")
        fun number(e: XmlElement?, n: String) = e?.child(n)?.attr("val")?.toDoubleOrNull()
        fun lines(name: String) = el?.child(name)?.let { g -> (looks.line(g.path("spPr", "ln")) ?: LookReader.Line()).over(LINE).stroke() }
        val own = looks.line(el?.path("spPr", "ln"))
        val marks = if (el?.child("majorTickMark") == null) "out" else el.child("majorTickMark")?.attr("val") ?: "cross"
        return SlideChart.Axis(
            shown = el != null && !el.child("delete")?.attr("val").yes(), text = run(el?.child("txPr"), all),
            least = number(scaling, "min"), most = number(scaling, "max"), step = number(el, "majorUnit"),
            grid = lines("majorGridlines"), line = (own ?: LookReader.Line()).over(LINE).stroke(),
            format = el?.child("numFmt")?.attr("formatCode"), reversed = scaling?.child("orientation")?.attr("val") == "maxMin",
            title = el?.child("title")?.let { title(it, all, all.sizePt ?: 10f, "Axis Title") },
            labels = el?.child("tickLblPos")?.attr("val") != "none", fine = lines("minorGridlines"), fineStep = number(el, "minorUnit"),
            ticks = (marks == "out" || marks == "cross") to (marks == "in" || marks == "cross"),
        )
    }

    /** The labels of a series, or the one of a point when they are given as [common]. */
    private fun labels(el: XmlElement?, all: SlideRun, ser: XmlElement, common: SlideChart.Labels? = null): SlideChart.Labels? {
        if (el == null || el.child("delete")?.let { it.attr("val") == null || it.attr("val").yes() } == true) return null
        fun on(n: String) = el.child(n)?.attr("val").yes()
        val rich = el.path("tx", "rich")
        val words = rich?.children("p")?.flatMapIndexed { i, p ->
            (if (i > 0) listOf(SlideChart.Piece("\n")) else emptyList()) + p.elements.mapNotNull { r ->
                val said = r.child("t")?.text().orEmpty()
                when (r.localName) {
                    "r" -> SlideChart.Piece(said)
                    "fld" -> if (r.attr("type") == "CELLRANGE") SlideChart.Piece(range(ser, el.child("idx")?.attr("val")?.toIntOrNull() ?: 0) ?: said) else SlideChart.Piece(said, r.attr("type"))
                    else -> null
                }
            }
        }?.takeIf { p -> p.any { it.text.isNotBlank() || it.field != null } }
        // One look for all of it: that of its longest piece.
        val main = rich?.descendants("r")?.maxByOrNull { it.child("t")?.text().orEmpty().length } ?: rich?.descendants("fld")?.firstOrNull()
        val text = run(rich, run(el.child("txPr"), all)).let { t -> main?.child("rPr")?.let { run(XmlElement("x", emptyMap(), listOf(XmlElement("defRPr", it.attributes, it.elements))), t) } ?: t }
        fun moved(n: String) = el.path("layout", "manualLayout", n)?.attr("val")?.toFloatOrNull()?.takeIf { it in -2f..2f } ?: 0f
        val l = SlideChart.Labels(
            on("showVal"), on("showCatName"), on("showPercent"), on("showSerName"), text, el.child("numFmt")?.let { f -> f.attr("formatCode").takeIf { !f.attr("sourceLinked").yes() } } ?: common?.format,
            el.child("dLblPos")?.attr("val") ?: common?.place, el.child("separator")?.text() ?: common?.separator ?: ", ",
            look(el).let { if (el.child("spPr") == null && common != null) common.look else it }, words, moved("x"), moved("y"),
            leaders = common?.leaders ?: on("showLeaderLines"),
        )
        if (common != null) return l
        val own = el.children("dLbl").mapNotNull { d -> d.child("idx")?.attr("val")?.toIntOrNull()?.let { it to labels(d, text, ser, l) } }.toMap()
        return SlideChart.Labels(l.value, l.category, l.share, l.series, l.text, l.format, l.place, l.separator, l.look, own = own, leaders = l.leaders).takeIf { it.shown || own.values.any { o -> o != null } }
    }

    /** What cells of the sheet say at point [i], for labels that take their words from there. */
    private fun range(ser: XmlElement, i: Int): String? =
        ser.child("extLst")?.descendants("dlblRangeCache")?.firstOrNull()?.children("pt")?.firstOrNull { it.attr("idx") == "$i" }?.child("v")?.text()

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
        val LINE = LookReader.Line(0.75f, Fill.Solid(0xFF868686))
        val GRAYS = listOf(0.115f, 0.45f, 0.25f, 0.015f, 0.7f, 0.4f)
        val KINDS = setOf(
            "barChart", "bar3DChart", "lineChart", "line3DChart", "stockChart", "areaChart", "area3DChart", "pieChart", "pie3DChart", "ofPieChart", "doughnutChart",
            "scatterChart", "bubbleChart", "radarChart",
        )
    }
}
