package com.office.app.ui.slides

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import com.office.app.export.Typesetter
import com.office.core.drawing.Fill
import com.office.core.drawing.Palette
import com.office.core.drawing.Stroke
import com.office.core.pptx.SlideChart
import com.office.core.pptx.SlideChart.Kind
import com.office.core.pptx.SlideChart.Stack
import com.office.core.pptx.SlideRun
import com.office.core.pptx.item
import com.office.core.pptx.look
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Draws a chart. Lengths are in points. */
internal class ChartPainter(private val set: Typesetter, private val paints: SlidePaints) {

    /** One line of text in the look of [run]. */
    private inner class Words(val text: String, run: SlideRun) {
        private val face = Typesetter.Face.of(run.look())
        private val size = run.sizePt ?: 10f
        private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = face.typeface
            textSize = size * FINE
            textScaleX = face.wide
            color = run.color?.toInt() ?: GRAY
        }
        val width = paint.measureText(text) / FINE
        val height = (face.ascent + face.descent) * size

        /** Draws it with its middle at [x] when [side] is 0, its left edge when it is -1 and its right edge when it is 1; [y] is the middle of its height. */
        fun draw(c: Canvas, x: Float, y: Float, side: Int = 0, turn: Float = 0f) {
            c.save()
            c.translate(x, y)
            if (turn != 0f) c.rotate(turn)
            c.translate(when (side) { -1 -> 0f; 1 -> -width; else -> -width / 2 }, (face.ascent - face.descent) * size / 2)
            c.scale(1 / FINE, 1 / FINE)
            c.drawText(text, 0f, 0f, paint)
            c.restore()
        }

        fun cut(room: Float, run: SlideRun): Words {
            if (width <= room || text.length < 3) return this
            val n = paint.breakText(text, true, room * FINE, null)
            return Words(text.take(max(1, n - 1)).trimEnd() + "…", run)
        }
    }

    private class Entry(val name: String, val fill: Fill?, val stroke: Stroke?, val dot: Fill?)

    fun draw(c: Canvas, chart: SlideChart, w: Float, h: Float) {
        val page = box(0f, 0f, w, h)
        chart.outside.fill?.let { paints.fill(c, page, it, w, h) }
        chart.outside.stroke?.let { paints.line(c, page, it) }
        val place = RectF(EDGE, EDGE, w - EDGE, h - EDGE)
        chart.title?.let { t ->
            val s = set.Stack(listOf(t.item()), place.width().coerceAtLeast(10f), { "" })
            s.draw(c, place.left, place.top)
            place.top += s.height + 6f
        }
        legend(c, chart, place)
        if (place.width() < 12f || place.height() < 12f) return
        val round = chart.groups.firstOrNull { it.round }
        when {
            round != null -> round(c, chart, round, place)
            chart.groups[0].kind == Kind.RADAR -> radar(c, chart, chart.groups[0], place)
            else -> plot(c, chart, place)
        }
    }

    private fun box(l: Float, t: Float, r: Float, b: Float) = Path().apply { addRect(l, t, r, b, Path.Direction.CW) }

    // --- the names of the series ---------------------------------------------------------------------

    private fun legend(c: Canvas, chart: SlideChart, place: RectF) {
        val side = chart.legend ?: return
        val single = chart.groups.singleOrNull()?.takeIf { g -> g.series.size == 1 && g.series[0].let { s -> s.points.size >= s.values.size && s.values.isNotEmpty() } }
        val round = chart.groups.firstOrNull { it.round }
        val entries = if (round != null || single != null) {
            val s = (round ?: single!!).series[0]
            s.values.indices.map { Entry(chart.categories.getOrNull(it)?.ifBlank { null } ?: "${it + 1}", s.points[it] ?: s.fill, null, null) }
        } else chart.groups.flatMap { g ->
            val all = g.series.map { s ->
                val line = g.kind == Kind.LINE || g.kind == Kind.POINTS || g.kind == Kind.RADAR
                Entry(s.name, if (line) null else s.fill, if (line) s.stroke else null, if (line && s.marker) s.markerFill ?: s.stroke?.let { Fill.Solid(it.color) } ?: s.fill else null)
            }
            // Next to a pile the names stand in the order of the pile.
            if (g.stack != Stack.NONE && g.kind != Kind.BAR && side in setOf("r", "l", "tr")) all.reversed() else all
        }.filter { it.name.isNotBlank() }
        if (entries.isEmpty()) return
        val key = 7f
        val words = entries.map { Words(it.name, chart.legendText) }
        val line = words.maxOf { it.height } * 1.25f
        if (side == "b" || side == "t") {
            val rows = ArrayList<MutableList<Int>>()
            var x = 0f
            for (i in words.indices) {
                val need = key * 2 + words[i].width + 12f
                if (rows.isEmpty() || x + need > place.width()) { rows += mutableListOf<Int>(); x = 0f }
                rows.last() += i
                x += need
            }
            val shown = rows.take(max(1, (place.height() * 0.35f / line).toInt()))
            val top = if (side == "t") place.top else place.bottom - line * shown.size
            for ((r, row) in shown.withIndex()) {
                var at = place.centerX() - row.sumOf { (key * 2 + words[it].width + 12f).toDouble() }.toFloat() / 2 + 6f
                for (i in row) { key(c, entries[i], at, top + line * (r + 0.5f), key); words[i].draw(c, at + key * 2, top + line * (r + 0.5f), -1); at += key * 2 + words[i].width + 12f }
            }
            if (side == "t") place.top += line * shown.size + 6f else place.bottom -= line * shown.size + 6f
        } else {
            val wide = min(words.maxOf { it.width } + key * 2 + 4f, place.width() * 0.4f)
            val shown = entries.indices.take(max(1, (place.height() / line).toInt()))
            val left = if (side == "l") place.left else place.right - wide
            val top = if (side == "tr") place.top else place.centerY() - line * shown.size / 2
            for (i in shown) { key(c, entries[i], left, top + line * (i + 0.5f), key); words[i].cut(wide - key * 2, chart.legendText).draw(c, left + key * 2, top + line * (i + 0.5f), -1) }
            if (side == "l") place.left += wide + 8f else place.right -= wide + 8f
        }
    }

    private fun key(c: Canvas, e: Entry, x: Float, y: Float, size: Float) {
        e.stroke?.let { s -> paints.line(c, Path().apply { moveTo(x - 3f, y); lineTo(x + size + 3f, y) }, s.copy(start = null, end = null)) }
        e.dot?.let { dot(c, x + size / 2, y, it) }
        e.fill?.let { f -> c.save(); c.translate(x, y - size / 2); paints.fill(c, box(0f, 0f, size, size), f, size, size); c.restore() }
    }

    private fun dot(c: Canvas, x: Float, y: Float, f: Fill, r: Float = 2.6f) {
        c.save()
        c.translate(x - r, y - r)
        paints.fill(c, Path().apply { addOval(0f, 0f, r * 2, r * 2, Path.Direction.CW) }, f, r * 2, r * 2)
        c.restore()
    }

    // --- round charts ---------------------------------------------------------------------------------

    private fun round(c: Canvas, chart: SlideChart, g: SlideChart.Group, place: RectF) {
        val outside = g.series.any { s -> s.labels?.let { it.place == "outEnd" || it.place == "bestFit" || it.place == null && it.category } == true }
        val r = min(place.width(), place.height()) / 2 * if (outside && g.kind == Kind.PIE) 0.8f else 0.96f
        val (cx, cy) = place.centerX() to place.centerY()
        val rings = if (g.kind == Kind.RING) g.series else g.series.take(1)
        val hole = if (g.kind == Kind.RING) r * g.hole.coerceIn(0.1f, 0.9f) else 0f
        for ((n, s) in rings.withIndex()) {
            val step = (r - hole) / rings.size
            val inner = hole + step * n
            val outer = inner + step
            val sum = s.values.sumOf { abs(it ?: 0.0) }.takeIf { it > 0 } ?: continue
            var at = g.start - 90f
            for ((i, v) in s.values.withIndex()) {
                val share = abs(v ?: 0.0) / sum
                val sweep = (share * 360).toFloat()
                if (sweep <= 0f) continue
                val path = Path()
                val out = RectF(cx - outer, cy - outer, cx + outer, cy + outer)
                if (sweep >= 359.99f) {
                    path.addOval(out, Path.Direction.CW)
                    if (inner > 0f) { path.addOval(RectF(cx - inner, cy - inner, cx + inner, cy + inner), Path.Direction.CCW) }
                } else if (inner > 0f) {
                    path.arcTo(out, at, sweep, true)
                    path.arcTo(RectF(cx - inner, cy - inner, cx + inner, cy + inner), at + sweep, -sweep, false)
                    path.close()
                } else {
                    path.moveTo(cx, cy)
                    path.arcTo(out, at, sweep, false)
                    path.close()
                }
                (s.points[i] ?: s.fill)?.let { f ->
                    c.save()
                    c.translate(cx - r, cy - r)
                    paints.fill(c, Path(path).apply { offset(r - cx, r - cy) }, f, r * 2, r * 2)
                    c.restore()
                }
                s.stroke?.let { paints.line(c, path, it) }
                s.labels?.let { l ->
                    val text = label(l, s, i, chart.categories.getOrNull(i).orEmpty(), share)
                    val words = text.split('\n').map { Words(it, l.text) }
                    val middle = (at + sweep / 2) * PI / 180
                    val fits = words.maxOf { it.width } < outer * sweep * PI / 180 * 0.8
                    val far = when {
                        g.kind == Kind.RING -> (inner + outer) / 2
                        l.place == "outEnd" || (l.place == "bestFit" || l.place == null) && !fits -> outer + words.maxOf { it.height } * 0.7f + abs(cos(middle)).toFloat() * words.maxOf { it.width } / 2
                        l.place == "inEnd" -> outer * 0.82f
                        l.place == "ctr" -> outer * 0.5f
                        else -> outer * 0.65f
                    }
                    val high = words[0].height
                    words.forEachIndexed { k, one -> one.draw(c, cx + (far * cos(middle)).toFloat(), cy + (far * sin(middle)).toFloat() + (k - (words.size - 1) / 2f) * high) }
                }
                at += sweep
            }
        }
    }

    private fun label(l: SlideChart.Labels, s: SlideChart.Series, i: Int, category: String, share: Double?): String {
        val v = s.values.getOrNull(i) ?: return ""
        return listOfNotNull(
            s.name.takeIf { l.series }, category.takeIf { l.category }, SlideChart.number(v, l.format ?: s.format).takeIf { l.value },
            share?.takeIf { l.share }?.let { SlideChart.number(it, l.format?.takeIf { f -> '%' in f } ?: "0%") },
        ).filter { it.isNotEmpty() }.joinToString(l.separator)
    }

    private fun radar(c: Canvas, chart: SlideChart, g: SlideChart.Group, place: RectF) {
        val n = max(chart.categories.size, g.series.maxOf { it.values.size })
        if (n < 3) return
        val scale = chart.scale(false)
        val names = (0 until n).map { Words(chart.categories.getOrElse(it) { "" }, chart.categoryAxis.text) }
        val r = (min(place.width() / 2 - names.maxOf { it.width }.coerceAtMost(place.width() / 4), place.height() / 2 - names[0].height * 1.3f)).coerceAtLeast(10f)
        val (cx, cy) = place.centerX() to place.centerY()
        fun at(i: Int, v: Float) = ((i.toDouble() / n - 0.25) * 2 * PI).let { a -> cx + (r * v * cos(a)).toFloat() to cy + (r * v * sin(a)).toFloat() }
        fun round(v: (Int) -> Float?) = Path().apply {
            var first = true
            for (i in 0 until n) { val (x, y) = at(i, v(i) ?: continue); if (first) moveTo(x, y) else lineTo(x, y); first = false }
            close()
        }
        chart.valueAxis.grid?.let { grid -> for (s in scale.steps.drop(1)) paints.line(c, round { scale.share(s).toFloat() }, grid) }
        for (i in 0 until n) {
            val (x, y) = at(i, 1f)
            chart.valueAxis.grid?.let { paints.line(c, Path().apply { moveTo(cx, cy); lineTo(x, y) }, it) }
            val (tx, ty) = at(i, 1f + names[i].height * 0.7f / r)
            names[i].draw(c, tx, ty, if (abs(tx - cx) < 2f) 0 else if (tx > cx) -1 else 1)
        }
        for (s in g.series) {
            val path = round { i -> s.values.getOrNull(i)?.let { scale.share(it).toFloat().coerceIn(0f, 1f) } }
            s.stroke?.let { paints.line(c, path, it) }
        }
        if (chart.valueAxis.shown) for (s in scale.steps) Words(SlideChart.number(s, chart.valueAxis.format), chart.valueAxis.text).draw(c, cx - 3f, cy - r * scale.share(s).toFloat(), 1)
    }

    // --- charts with two axes ---------------------------------------------------------------------------

    private fun plot(c: Canvas, chart: SlideChart, place: RectF) {
        val onSide = chart.groups.any { it.kind == Kind.BAR }
        val points = chart.groups.all { it.kind == Kind.POINTS }
        // As many steps as their numbers have room beside each other.
        fun steps(a: SlideChart.Axis, upright: Boolean): Int {
            val size = a.text.sizePt ?: 10f
            return (if (upright) place.height() * 0.85f / (size * 1.35f) else place.width() * 0.85f / (size * 3f)).toInt().coerceIn(1, 11)
        }
        val scale = chart.scale(false, steps(chart.valueAxis, !onSide))
        val second = chart.secondAxis?.let { chart.scale(true, steps(it, !onSide)) }
        val shares = chart.groups.any { it.stack == Stack.SHARE }
        fun words(s: SlideChart.Scale, a: SlideChart.Axis, share: Boolean) =
            s.steps.map { Words(SlideChart.number(it, if (share && (a.format == null || a.format.equals("General", true))) "0%" else a.format), a.text) }

        val values = words(scale, chart.valueAxis, shares)
        val valueShown = chart.valueAxis.shown && chart.valueAxis.labels
        val n = max(chart.categories.size, chart.groups.maxOf { g -> g.series.maxOf { it.values.size } }).coerceAtLeast(1)
        val across = if (points) chart.acrossScale(steps(chart.categoryAxis, false)) else null
        val names = if (across != null) words(across, chart.categoryAxis, false) else (0 until n).map { Words(chart.categories.getOrElse(it) { "${it + 1}" }, chart.categoryAxis.text) }
        val namesShown = chart.categoryAxis.shown && chart.categoryAxis.labels && names.any { it.text.isNotBlank() }

        // --- titles of the axes
        fun title(a: SlideChart.Axis, upright: Boolean) = a.title?.let { t -> set.Stack(listOf(t.item()), (if (upright) place.height() else place.width()).coerceAtLeast(10f), { "" }) }
        val leftTitle = title(if (onSide) chart.categoryAxis else chart.valueAxis, true)
        val lowTitle = title(if (onSide) chart.valueAxis else chart.categoryAxis, false)
        leftTitle?.let { t ->
            c.save()
            c.translate(place.left, place.centerY() + t.width / 2)
            c.rotate(-90f)
            t.draw(c, 0f, 0f)
            c.restore()
            place.left += t.height + 4f
        }
        lowTitle?.let { t -> t.draw(c, place.left, place.bottom - t.height); place.bottom -= t.height + 4f }

        // --- room for the names at the axes
        var turned = 0f
        var wrapped: List<List<Words>>? = null
        if (onSide) {
            if (namesShown) place.left += min(names.maxOf { it.width }, place.width() * 0.4f) + 5f
            if (valueShown) place.bottom -= values[0].height * 1.3f
            place.right -= if (valueShown) values.last().width / 2 else 0f
        } else {
            if (valueShown) place.left += values.maxOf { it.width } + 5f
            if (second != null && chart.secondAxis!!.shown) place.right -= words(second, chart.secondAxis!!, false).maxOf { it.width } + 5f
            if (namesShown) {
                val slot = place.width() / if (across != null) names.size else n
                val high = names[0].height
                when {
                    names.maxOf { it.width } <= slot * 0.96f -> place.bottom -= high * 1.4f
                    names.all { w -> w.text.split(' ').all { Words(it, chart.categoryAxis.text).width <= slot * 0.96f } } && names.any { ' ' in it.text } -> {
                        wrapped = names.map { w -> lines(w.text, slot * 0.96f, chart.categoryAxis.text) }
                        place.bottom -= high * (wrapped.maxOf { it.size } + 0.4f)
                    }
                    else -> { turned = -45f; place.bottom -= min((names.maxOf { it.width } + high) * 0.72f, place.height() * 0.35f) + 3f }
                }
            }
        }
        if (place.width() < 8f || place.height() < 8f) return
        chart.inside?.let { f -> c.save(); c.translate(place.left, place.top); paints.fill(c, box(0f, 0f, place.width(), place.height()), f, place.width(), place.height()); c.restore() }

        // --- the way from a value to its place
        fun along(share: Float, reversed: Boolean) = if (reversed) 1 - share else share
        fun value(v: Double, s: SlideChart.Scale, a: SlideChart.Axis): Float {
            val share = along(s.share(v).toFloat().coerceIn(-0.05f, 1.05f), a.reversed)
            return if (onSide) place.left + share * place.width() else place.bottom - share * place.height()
        }
        val slot = (if (onSide) place.height() else place.width()) / n
        val back = chart.categoryAxis.reversed
        // Areas go from edge to edge, everything else stands in the middle of its part of the axis.
        val edges = chart.groups.all { it.kind == Kind.AREA } && n > 1
        fun middle(i: Int): Float {
            val at = if (edges) i.toFloat() / (n - 1) * n else i + 0.5f
            return if (onSide) (if (back) place.top + at * slot else place.bottom - at * slot) else if (back) place.right - at * slot else place.left + at * slot
        }

        // --- lines behind the values
        for ((k, s) in scale.steps.withIndex()) {
            val at = value(s, scale, chart.valueAxis)
            chart.valueAxis.grid?.takeIf { chart.valueAxis.shown || chart.valueAxis.grid != null }?.let { g -> paints.line(c, Path().apply { if (onSide) { moveTo(at, place.top); lineTo(at, place.bottom) } else { moveTo(place.left, at); lineTo(place.right, at) } }, g) }
            if (valueShown) if (onSide) values[k].draw(c, at, place.bottom + values[k].height * 0.75f) else values[k].draw(c, place.left - 5f, at, 1)
        }
        if (across != null) for (s in across.steps) chart.categoryAxis.grid?.let { g ->
            val x = place.left + along(across.share(s).toFloat(), back) * place.width()
            paints.line(c, Path().apply { moveTo(x, place.top); lineTo(x, place.bottom) }, g)
        }
        if (second != null) chart.secondAxis!!.takeIf { it.shown && it.labels }?.let { a ->
            words(second, a, false).forEachIndexed { k, w -> w.draw(c, place.right + 5f, value(second.steps[k], second, a), -1) }
        }

        // --- the values
        c.save()
        c.clipRect(place.left - 6f, place.top - 6f, place.right + 6f, place.bottom + 6f)
        val order = listOf(Kind.AREA, Kind.COLUMN, Kind.BAR, Kind.LINE, Kind.POINTS)
        for (g in chart.groups.sortedBy { order.indexOf(it.kind) }) {
            val s = if (g.second && second != null) second else scale
            val a = if (g.second && second != null) chart.secondAxis!! else chart.valueAxis
            when (g.kind) {
                Kind.COLUMN, Kind.BAR -> bars(c, chart, g, slot, onSide, ::middle) { value(it, s, a) }
                Kind.AREA, Kind.LINE -> curves(c, chart, g, ::middle, n) { value(it, s, a) }
                else -> scatter(c, g, chart, { place.left + along(across!!.share(it).toFloat(), back) * place.width() }) { value(it, s, a) }
            }
        }
        c.restore()

        // --- the axes and their names
        val zero = value(0.0.coerceIn(scale.from, scale.to), scale, chart.valueAxis)
        if (chart.categoryAxis.shown) chart.categoryAxis.line?.let { l -> paints.line(c, Path().apply { if (onSide) { moveTo(zero, place.top); lineTo(zero, place.bottom) } else { moveTo(place.left, zero); lineTo(place.right, zero) } }, l) }
        if (chart.valueAxis.shown) chart.valueAxis.line?.let { l -> paints.line(c, Path().apply { if (onSide) { moveTo(place.left, place.bottom); lineTo(place.right, place.bottom) } else { moveTo(place.left, place.top); lineTo(place.left, place.bottom) } }, l) }
        if (!namesShown) return
        if (across != null) {
            names.forEachIndexed { k, w -> w.draw(c, place.left + along(across.share(across.steps[k]).toFloat(), back) * place.width(), place.bottom + w.height * 0.8f) }
            return
        }
        val high = names[0].height
        // Where the names would lie on each other, some are left out.
        val every = max(1, ceil(high * (if (turned != 0f) 1.1f else 1f) / slot).toInt()).let { if (onSide || turned != 0f) it else 1 }
        for (i in 0 until n step every) when {
            onSide -> names[i].cut(place.left - EDGE, chart.categoryAxis.text).draw(c, place.left - 5f, middle(i), 1)
            wrapped != null -> wrapped[i].forEachIndexed { k, w -> w.draw(c, middle(i), place.bottom + high * (k + 0.75f)) }
            turned != 0f -> names[i].cut(place.height() * 0.6f, chart.categoryAxis.text).draw(c, middle(i) + 2f, place.bottom + high * 0.5f + 2f, 1, turned)
            else -> names[i].draw(c, middle(i), place.bottom + high * 0.8f)
        }
    }

    private fun lines(text: String, room: Float, run: SlideRun): List<Words> {
        val out = ArrayList<String>()
        for (word in text.split(' ')) if (out.isNotEmpty() && Words(out.last() + " " + word, run).width <= room) out[out.lastIndex] += " $word" else out += word
        return out.take(4).map { Words(it, run) }
    }

    /** Where a value of a pile begins and ends. */
    private fun piles(g: SlideChart.Group): List<List<Pair<Double, Double>?>> {
        val n = g.series.maxOf { it.values.size }
        val up = DoubleArray(n)
        val down = DoubleArray(n)
        val sums = DoubleArray(n) { i -> if (g.stack == Stack.SHARE) g.series.sumOf { abs(it.values.getOrNull(i) ?: 0.0) }.takeIf { it > 0 } ?: 1.0 else 1.0 }
        return g.series.map { s ->
            (0 until n).map { i ->
                val v = (s.values.getOrNull(i) ?: return@map null) / sums[i]
                if (g.stack == Stack.NONE) 0.0 to v
                else if (v >= 0) (up[i] to up[i] + v).also { up[i] += v } else (down[i] to down[i] + v).also { down[i] += v }
            }
        }
    }

    private fun bars(c: Canvas, chart: SlideChart, g: SlideChart.Group, slot: Float, onSide: Boolean, middle: (Int) -> Float, value: (Double) -> Float) {
        val piled = g.stack != Stack.NONE
        val count = if (piled) 1 else g.series.size
        val overlap = if (piled) 1f else g.overlap
        val wide = slot / (count - (count - 1) * overlap + g.gap)
        val whole = wide * (count - (count - 1) * overlap)
        val piles = piles(g)
        for ((k, s) in g.series.withIndex()) for ((i, part) in piles[k].withIndex()) {
            val (from, to) = part ?: continue
            val at = k * wide * (1 - overlap).let { if (piled) 0f else it }
            // The first series of bars that lie on their side is the lowest.
            val a = if (onSide != chart.categoryAxis.reversed) middle(i) + whole / 2 - at - wide else middle(i) - whole / 2 + at
            val p = value(from)
            val q = value(to)
            val r = if (onSide) RectF(min(p, q), a, max(p, q), a + wide) else RectF(a, min(p, q), a + wide, max(p, q))
            c.save()
            c.translate(r.left, r.top)
            val path = box(0f, 0f, r.width(), r.height())
            (s.points[i] ?: s.fill)?.let { paints.fill(c, path, it, r.width(), r.height()) }
            s.stroke?.let { paints.line(c, path, it) }
            c.restore()
            val l = s.labels ?: continue
            val w = Words(label(l, s, i, chart.categories.getOrNull(i).orEmpty(), null), l.text)
            val ahead = to >= from
            val where = l.place ?: if (piled) "ctr" else "outEnd"
            if (onSide) {
                val x = when (where) { "ctr" -> r.centerX(); "inEnd" -> q + (if (ahead) -3f else 3f); "inBase" -> p + (if (ahead) 3f else -3f); else -> q + (if (ahead) 3f else -3f) }
                w.draw(c, x, r.centerY(), when (where) { "ctr" -> 0; "inEnd" -> if (ahead) 1 else -1; else -> if (ahead) -1 else 1 })
            } else {
                val half = w.height * 0.55f
                val y = when (where) { "ctr" -> r.centerY(); "inEnd" -> q + (if (ahead) half else -half); "inBase" -> p + (if (ahead) -half else half); else -> q + (if (ahead) -half else half) }
                w.draw(c, r.centerX(), y)
            }
        }
    }

    private fun curves(c: Canvas, chart: SlideChart, g: SlideChart.Group, middle: (Int) -> Float, n: Int, value: (Double) -> Float) {
        val piles = piles(g)
        for ((k, s) in g.series.withIndex()) {
            val spots = piles[k].mapIndexedNotNull { i, v -> if (i >= n) null else v?.let { middle(i) to value(it.second) } }
            if (spots.isEmpty()) continue
            val path = Path()
            // A line is broken where a value is missing.
            var before = -2
            var last = 0
            for ((i, v) in piles[k].withIndex()) {
                if (v == null || i >= n) continue
                val (x, y) = middle(i) to value(v.second)
                if (i != before + 1 && g.kind == Kind.LINE) path.moveTo(x, y) else if (path.isEmpty) path.moveTo(x, y)
                else if (s.smooth && last > 0) smooth(path, spots, last - 1) else path.lineTo(x, y)
                before = i
                last++
            }
            if (g.kind == Kind.AREA) {
                val low = piles[k].mapIndexedNotNull { i, v -> if (i >= n) null else v?.let { middle(i) to value(it.first) } }
                for ((x, y) in low.asReversed()) path.lineTo(x, y)
                path.close()
                val b = RectF().also { path.computeBounds(it, true) }
                s.fill?.let { f -> c.save(); c.translate(b.left, b.top); paints.fill(c, Path(path).apply { offset(-b.left, -b.top) }, f, b.width(), b.height()); c.restore() }
            }
            s.stroke?.let { paints.line(c, path, it) }
            marks(c, chart, g, s, spots)
        }
    }

    private fun scatter(c: Canvas, g: SlideChart.Group, chart: SlideChart, across: (Double) -> Float, value: (Double) -> Float) {
        for (s in g.series) {
            val spots = s.values.mapIndexedNotNull { i, v -> val x = if (s.across != null) s.across!!.getOrNull(i) else i + 1.0; if (v == null || x == null) null else across(x) to value(v) }
            s.stroke?.let { stroke ->
                val path = Path()
                spots.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x, y) else if (s.smooth) smooth(path, spots, i - 1) else path.lineTo(x, y) }
                paints.line(c, path, stroke)
            }
            marks(c, chart, g, s, spots)
        }
    }

    private fun marks(c: Canvas, chart: SlideChart, g: SlideChart.Group, s: SlideChart.Series, spots: List<Pair<Float, Float>>) {
        val color = s.markerFill ?: (s.stroke?.let { Fill.Solid(it.color) } ?: s.fill)
        if (s.marker && color != null) for ((x, y) in spots) dot(c, x, y, color)
        val l = s.labels ?: return
        val shown = s.values.indices.filter { s.values[it] != null }
        for ((k, i) in shown.withIndex()) {
            val (x, y) = spots.getOrNull(k) ?: continue
            val w = Words(label(l, s, i, chart.categories.getOrNull(i).orEmpty(), null), l.text)
            when (l.place) {
                "b" -> w.draw(c, x, y + w.height * 0.8f)
                "l" -> w.draw(c, x - 5f, y, 1)
                "ctr" -> w.draw(c, x, y)
                "t" -> w.draw(c, x, y - w.height * 0.8f)
                else -> if (g.kind == Kind.AREA) w.draw(c, x, y - w.height * 0.8f) else w.draw(c, x + 5f, y, -1)
            }
        }
    }

    /** A curve from spot [i] to the next one that goes smoothly through its neighbours. */
    private fun smooth(path: Path, p: List<Pair<Float, Float>>, i: Int) {
        val (x0, y0) = p[max(0, i - 1)]
        val (x1, y1) = p[i]
        val (x2, y2) = p[min(p.lastIndex, i + 1)]
        val (x3, y3) = p[min(p.lastIndex, i + 2)]
        path.cubicTo(x1 + (x2 - x0) / 6, y1 + (y2 - y0) / 6, x2 - (x3 - x1) / 6, y2 - (y3 - y1) / 6, x2, y2)
    }

    private companion object {
        const val EDGE = 6f
        const val FINE = 10f
        val GRAY = Palette.mix(0xFF000000, 0xFFFFFFFF, 0.35).toInt()
    }
}
