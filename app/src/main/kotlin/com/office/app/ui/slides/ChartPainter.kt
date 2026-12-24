package com.office.app.ui.slides

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import com.office.app.export.Typesetter
import com.office.core.drawing.Fill
import com.office.core.drawing.Palette
import com.office.core.drawing.ShapeLook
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

    /** What stands at a point: one or more lines. */
    private inner class Tag(private val l: SlideChart.Labels, text: String, room: Float = Float.MAX_VALUE) {
        private val lines = text.trim('\n').split('\n').flatMap { line -> Words(line, l.text).let { if (it.width <= room) listOf(it) else lines(line, room, l.text) } }
        private val high = lines[0].height
        val width = lines.maxOf { it.width }
        val height = high * lines.size

        /** The box it takes when it is drawn there. */
        fun around(x: Float, y: Float, side: Int = 0): RectF {
            val middle = x + l.right * wide - side * width / 2
            val at = y + l.down * tall
            return RectF(middle - width / 2 - 3f, at - height / 2 - 1.5f, middle + width / 2 + 3f, at + height / 2 + 1.5f)
        }

        /** Draws it as [Words.draw] does, or where it was moved to from there. */
        fun draw(c: Canvas, x: Float, y: Float, side: Int = 0) {
            val middle = x + l.right * wide - side * width / 2
            val at = y + l.down * tall
            val b = around(x, y, side)
            if (l.look.visible) {
                c.save()
                c.translate(b.left, b.top)
                behind(c, l.look, b.width(), b.height())
                c.restore()
            }
            lines.forEachIndexed { k, one -> one.draw(c, middle, at + (k - (lines.size - 1) / 2f) * high) }
        }
    }

    /** The size of the chart that is being drawn. */
    private var wide = 0f
    private var tall = 0f

    private fun behind(c: Canvas, look: ShapeLook, w: Float, h: Float) {
        look.fill?.let { paints.fill(c, box(0f, 0f, w, h), it, w, h) }
        look.stroke?.let { paints.line(c, box(0f, 0f, w, h), it) }
    }

    private class Entry(val name: String, val fill: Fill?, val stroke: Stroke?, val dot: Fill?)

    fun draw(c: Canvas, chart: SlideChart, w: Float, h: Float) {
        wide = w
        tall = h
        behind(c, chart.outside, w, h)
        val place = RectF(EDGE, EDGE, w - EDGE, h - EDGE)
        // How much of the top a title lies over that takes no room from the values.
        var covered = 0f
        chart.title?.let { t ->
            val own = chart.titlePlace
            val most = place.width().coerceAtLeast(10f)
            // A title at a place of its own is only as wide as its words.
            val words = t.text.split('\n').maxOf { line -> Words(line, t.runs.maxBy { it.sizePt ?: 10f }).width }.plus(2f).coerceAtMost(most)
            val s = set.Stack(listOf(t.item()), if (own.x == null) most else words, { "" })
            val (x, y) = (own.x?.let { it * w } ?: place.left) to (own.y?.let { it * h } ?: (place.top + h * AIR))
            if (chart.titleLook.visible) {
                c.save()
                c.translate(if (own.x == null) place.centerX() - words / 2 - 4f else x - 4f, y - 2f)
                behind(c, chart.titleLook, words + 8f, s.height + 4f)
                c.restore()
            }
            s.draw(c, x, y)
            if (own.over) covered = y + s.height + 2f else if ((own.y ?: 0f) < 0.4f) place.top += s.height + 4f + h * AIR * 2
        }
        legend(c, chart, place, w, h, covered)
        val own = chart.plotPlace.takeIf { it.whole }
        if (own != null) place.set(own.x!! * w, own.y!! * h, (own.x!! + own.width!!) * w, (own.y!! + own.height!!) * h)
        if (place.width() < 12f || place.height() < 12f) return
        val round = chart.groups.firstOrNull { it.round }
        when {
            round != null -> round(c, chart, round, place, own != null)
            chart.groups[0].kind == Kind.RADAR -> radar(c, chart, chart.groups[0], place)
            else -> plot(c, chart, place, own?.inner == true, w, h)
        }
    }

    private fun box(l: Float, t: Float, r: Float, b: Float) = Path().apply { addRect(l, t, r, b, Path.Direction.CW) }

    // --- the names of the series ---------------------------------------------------------------------

    private fun legend(c: Canvas, chart: SlideChart, place: RectF, w: Float, h: Float, covered: Float) {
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
            // Next to a pile, or to bars that begin at the bottom, the names stand in the order of what is beside them.
            if ((g.kind == Kind.BAR) == (g.stack == Stack.NONE) && g.kind in PILED && side in setOf("r", "l", "tr")) all.reversed() else all
        }.filter { it.name.isNotBlank() }
        if (entries.isEmpty()) return
        val key = (chart.legendText.sizePt ?: 10f) * 0.7f
        val words = entries.map { Words(it.name, chart.legendText) }
        val line = words.maxOf { it.height } * 1.25f
        val own = chart.legendPlace
        val full = RectF(place)
        if (own.whole) {
            // As many columns as there is room for, spread over the whole of the box.
            val box = RectF(own.x!! * w, own.y!! * h, (own.x!! + own.width!!) * w, (own.y!! + own.height!!) * h)
            val room = box.width() - key * 1.6f
            val rows = words.map { if (it.width <= room) listOf(it) else lines(it.text, room, chart.legendText).map { l -> l.cut(room, chart.legendText) } }
            val wide = rows.maxOf { r -> r.maxOf { it.width } } + key * 2
            val columns = (box.width() / (wide + 4f)).toInt().coerceIn(1, entries.size)
            val high = box.height() / ((entries.size + columns - 1) / columns)
            for (i in entries.indices) {
                val x = box.left + box.width() / columns * (i % columns + 0.5f) - wide / 2
                val y = box.top + high * (i / columns + 0.5f)
                key(c, entries[i], x, y - line * (rows[i].size - 1) / 2, key)
                rows[i].forEachIndexed { k, one -> one.draw(c, x + key * 2, y + line * (k - (rows[i].size - 1) / 2f), -1) }
            }
            // The values keep the largest part that is left beside it.
            listOf(
                RectF(place.left, max(place.top, box.bottom + 6f), place.right, place.bottom), RectF(place.left, place.top, place.right, min(place.bottom, box.top - 6f)),
                RectF(max(place.left, box.right + 8f), place.top, place.right, place.bottom), RectF(place.left, place.top, min(place.right, box.left - 8f), place.bottom),
            ).maxBy { max(0f, it.width()) * max(0f, it.height()) }.let { if (it.width() > 0 && it.height() > 0) place.set(it) }
        } else if (side == "b" || side == "t") {
            val rows = ArrayList<MutableList<Int>>()
            var x = 0f
            for (i in words.indices) {
                val need = key * 2 + words[i].width + 12f
                if (rows.isEmpty() || x + need > place.width()) { rows += mutableListOf<Int>(); x = 0f }
                rows.last() += i
                x += need
            }
            val shown = rows.take(max(1, (place.height() * 0.35f / line).toInt()))
            val top = if (side == "t") max(place.top, covered) else place.bottom - line * shown.size
            for ((r, row) in shown.withIndex()) {
                var at = place.centerX() - row.sumOf { (key * 2 + words[it].width + 12f).toDouble() }.toFloat() / 2 + 6f
                for (i in row) { key(c, entries[i], at, top + line * (r + 0.5f), key); words[i].draw(c, at + key * 2, top + line * (r + 0.5f), -1); at += key * 2 + words[i].width + 12f }
            }
            if (side == "t") place.top = top + line * shown.size + 6f else place.bottom -= line * shown.size + 6f
        } else {
            val most = place.width() * 0.4f - key * 2
            val rows = words.map { if (it.width <= most) listOf(it) else lines(it.text, most, chart.legendText).map { l -> l.cut(most, chart.legendText) } }
            val wide = rows.maxOf { r -> r.maxOf { it.width } } + key * 2 + 4f
            var y = 0f
            val shown = entries.indices.takeWhile { i -> (i == 0 || y + line * rows[i].size <= place.height()).also { if (it) y += line * rows[i].size } }
            val left = if (side == "l") place.left else place.right - wide
            y = if (side == "tr") max(place.top, covered) else place.centerY() - y / 2
            for (i in shown) {
                key(c, entries[i], left, y + line / 2, key)
                for (one in rows[i]) { one.draw(c, left + key * 2, y + line / 2, -1); y += line }
            }
            if (side == "l") place.left += wide + 8f else place.right -= wide + 8f
        }
        if (own.over) place.set(full)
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

    private fun round(c: Canvas, chart: SlideChart, g: SlideChart.Group, place: RectF, given: Boolean) {
        val outside = g.series.any { s -> s.labels?.let { it.place == "outEnd" || it.place == "bestFit" || it.place == null && it.category } == true }
        // Seen from above at a slant a pie is an ellipse with a wall in front.
        val flat = g.tilt?.let { sin(it * PI / 180).toFloat() } ?: 1f
        val wall = g.tilt?.let { cos(it * PI / 180).toFloat() * WALL } ?: 0f
        val apart = if (g.kind == Kind.PIE) g.series.first().apart else emptyMap()
        val r = min(place.width() / 2, place.height() / (2 * flat + wall)) * (if (given) 1f else if (outside && g.kind == Kind.PIE) 0.8f else 0.96f) / (1 + (apart.values.maxOrNull() ?: 0f))
        val deep = r * wall
        val (middleX, middleY) = place.centerX() to place.centerY() - deep / 2
        val rings = if (g.kind == Kind.RING) g.series else g.series.take(1)
        val hole = if (g.kind == Kind.RING) r * g.hole.coerceIn(0.1f, 0.9f) else 0f
        for ((n, s) in rings.withIndex()) {
            val step = (r - hole) / rings.size
            val inner = hole + step * n
            val outer = inner + step
            val sum = s.values.sumOf { abs(it ?: 0.0) }.takeIf { it > 0 } ?: continue
            var at = g.start - 90f
            fun away(i: Int, start: Float, sweep: Float) = ((apart[i] ?: apart[-1] ?: 0f) * r).let { a -> ((start + sweep / 2) * PI / 180).let { middleX + a * cos(it).toFloat() to middleY + a * flat * sin(it).toFloat() } }
            if (deep > 0f) walls(c, s, at, sum, r, flat, deep, ::away)
            for ((i, v) in s.values.withIndex()) {
                val share = abs(v ?: 0.0) / sum
                val sweep = (share * 360).toFloat()
                if (sweep <= 0f) continue
                val (cx, cy) = away(i, at, sweep)
                val path = Path()
                val out = RectF(cx - outer, cy - outer * flat, cx + outer, cy + outer * flat)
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
                (if (i in s.edges) s.edges[i] else s.stroke)?.let { paints.line(c, path, it) }
                s.label(i)?.let { l ->
                    val tag = Tag(l, label(l, s, i, chart.categories.getOrNull(i).orEmpty(), share), wide * 0.2f)
                    val middle = (at + sweep / 2) * PI / 180
                    val fits = tag.width < outer * sweep * PI / 180 * 0.8
                    val far = when {
                        g.kind == Kind.RING -> (inner + outer) / 2
                        l.place == "outEnd" || (l.place == "bestFit" || l.place == null) && !fits -> outer + tag.height * 0.7f + abs(cos(middle)).toFloat() * tag.width / 2
                        l.place == "inEnd" -> outer * 0.82f
                        l.place == "ctr" -> outer * 0.5f
                        else -> outer * 0.65f
                    }
                    val low = if (far > outer && sin(middle) > 0) deep else 0f
                    val (x, y) = cx + (far * cos(middle)).toFloat() to cy + (far * sin(middle)).toFloat() * (if (far > outer) max(flat, 0.7f) else flat) + low
                    if (l.leaders && (l.right != 0f || l.down != 0f)) {
                        val b = tag.around(x, y)
                        val (ex, ey) = cx + (outer * cos(middle)).toFloat() to cy + (outer * flat * sin(middle)).toFloat()
                        val (tx, ty) = ex.coerceIn(b.left, b.right) to ey.coerceIn(b.top, b.bottom)
                        if (abs(tx - ex) + abs(ty - ey) > 8f) paints.line(c, Path().apply { moveTo(ex, ey); lineTo(tx, ty) }, Stroke(0.75f, 0xFF868686))
                    }
                    tag.draw(c, x, y)
                }
                at += sweep
            }
        }
    }

    /** The side of a pie with depth, as far as it is seen from the front. */
    private fun walls(c: Canvas, s: SlideChart.Series, start: Float, sum: Double, r: Float, flat: Float, deep: Float, away: (Int, Float, Float) -> Pair<Float, Float>) {
        var at = start
        val slices = s.values.mapIndexed { i, v -> Triple(i, at, (abs(v ?: 0.0) / sum * 360).toFloat()).also { at += it.third } }.filter { it.third > 0f }
        // Those further behind are covered by the ones in front of them.
        for ((i, from, sweep) in slices.sortedBy { (_, from, sweep) -> sin((from + sweep / 2) * PI / 180) }) {
            val color = (s.points[i] ?: s.fill)?.main ?: continue
            val (cx, cy) = away(i, from, sweep)
            fun spot(a: Float) = (a * PI / 180).let { cx + r * cos(it).toFloat() to cy + r * flat * sin(it).toFloat() }
            val path = Path()
            fun side(points: List<Pair<Float, Float>>) {
                points.forEachIndexed { k, (x, y) -> if (k == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                for ((x, y) in points.asReversed()) path.lineTo(x, y + deep)
                path.close()
            }
            // The edges to the middle show where a slice stands away from its neighbours.
            if (s.apart.isNotEmpty()) for (a in listOf(from, from + sweep)) side(listOf(cx to cy, spot(a)))
            for (turn in -1..2) {
                val a = max(from, turn * 360f)
                val b = min(from + sweep, turn * 360f + 180f)
                if (b > a) side((0..max(2, ((b - a) / 4).toInt())).let { steps -> steps.map { spot(a + (b - a) * it / steps.last) } })
            }
            if (!path.isEmpty) paints.fill(c, path, Fill.Solid(Palette.mix(color, 0xFF000000, 0.3)), wide, tall)
        }
    }

    private fun label(l: SlideChart.Labels, s: SlideChart.Series, i: Int, category: String, share: Double?): String {
        val v = s.values.getOrNull(i) ?: return ""
        l.words?.let { all ->
            return all.joinToString("") { p ->
                when (p.field) {
                    "VALUE", "YVALUE" -> SlideChart.number(v, l.format ?: s.format)
                    "XVALUE" -> s.across?.getOrNull(i)?.let { SlideChart.number(it, null) } ?: category
                    "CATEGORYNAME" -> category
                    "SERIESNAME" -> s.name
                    "PERCENTAGE" -> SlideChart.number(share ?: 0.0, l.format?.takeIf { '%' in it } ?: "0%")
                    else -> p.text
                }
            }
        }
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
            if (g.filled) s.fill?.let { f -> c.save(); c.translate(cx - r, cy - r); paints.fill(c, Path(path).apply { offset(r - cx, r - cy) }, f, r * 2, r * 2); c.restore() }
            s.stroke?.let { paints.line(c, path, it) }
        }
        if (chart.valueAxis.shown) for (s in scale.steps) Words(SlideChart.number(s, chart.valueAxis.format), chart.valueAxis.text).draw(c, cx - 3f, cy - r * scale.share(s).toFloat(), 1)
    }

    // --- charts with two axes ---------------------------------------------------------------------------

    /** [place] is that of the values alone when it is [inner], else that of the names at the axes as well. */
    private fun plot(c: Canvas, chart: SlideChart, place: RectF, inner: Boolean, w: Float, h: Float) {
        val onSide = chart.groups.any { it.kind == Kind.BAR }
        val points = chart.groups.all { it.kind == Kind.POINTS }
        // As many steps as their numbers have room beside each other.
        fun steps(a: SlideChart.Axis, upright: Boolean): Int {
            val size = a.text.sizePt ?: 10f
            return (if (upright) place.height() * 0.85f / (size * 1.35f) else place.width() * 0.85f / (size * 3f)).toInt().coerceIn(1, 10)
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
        val rightTitle = if (second != null && !onSide) title(chart.secondAxis!!, true) else null
        // How much stands beside and below the values: the names, and behind them the titles.
        var before = 0f
        var behind = 0f
        var below = 0f
        /** Takes room from the values for the names, unless their place is given. */
        fun room(l: Float = 0f, r: Float = 0f, b: Float = 0f) {
            before += l; behind += r; below += b
            if (!inner) { place.left += l; place.right -= r; place.bottom -= b }
        }
        leftTitle?.let { t -> if (!inner) place.left += t.height + 4f }
        rightTitle?.let { t -> if (!inner) place.right -= t.height + 4f }
        lowTitle?.let { t -> if (!inner) place.bottom -= t.height + 4f }

        // --- room for the names at the axes
        var turned = 0f
        var wrapped: List<List<Words>>? = null
        val sheet = chart.table?.takeIf { across == null }?.let { Sheet(chart, it, n) }
        if (onSide) {
            if (valueShown) room(b = values[0].height * 1.3f)
            sheet?.let { room(b = it.height) }
            val wide = if (namesShown) min(names.maxOf { it.width }, place.width() * 0.4f) + 5f else 0f
            room(l = max(wide, sheet?.stub ?: 0f), r = if (valueShown) values.last().width / 2 else 0f)
        } else {
            room(l = max(if (valueShown) values.maxOf { it.width } + 5f else 0f, sheet?.stub ?: 0f))
            if (second != null && chart.secondAxis!!.shown) room(r = words(second, chart.secondAxis!!, false).maxOf { it.width } + 5f)
            if (sheet != null) room(b = sheet.height)
            else if (namesShown) {
                val slot = place.width() / if (across != null) names.size else n
                val high = names[0].height
                when {
                    names.maxOf { it.width } <= slot * 0.96f -> room(b = high * 1.4f)
                    names.all { w -> w.text.split(' ').all { Words(it, chart.categoryAxis.text).width <= slot * 0.96f } } && names.any { ' ' in it.text } -> {
                        wrapped = names.map { w -> lines(w.text, slot * 0.96f, chart.categoryAxis.text) }
                        room(b = high * (wrapped.maxOf { it.size } + 0.4f))
                    }
                    else -> { turned = -45f; room(b = min((names.maxOf { it.width } + high) * 0.72f, place.height() * 0.35f) + 3f) }
                }
            }
        }
        if (place.width() < 8f || place.height() < 8f) return
        fun upright(t: Typesetter.Stack, x: Float) {
            c.save()
            c.translate(x, place.centerY() + t.width / 2)
            c.rotate(-90f)
            t.draw(c, 0f, 0f)
            c.restore()
        }
        leftTitle?.let { t -> upright(t, max(if (inner) 2f else 0f, place.left - before - 4f - t.height)) }
        rightTitle?.let { t -> upright(t, place.right + behind + 4f) }
        lowTitle?.let { t -> t.draw(c, place.centerX() - t.width / 2, min(place.bottom + below + 4f, h - t.height)) }
        chart.inside?.let { f -> c.save(); c.translate(place.left, place.top); paints.fill(c, box(0f, 0f, place.width(), place.height()), f, place.width(), place.height()); c.restore() }
        chart.insideLine?.let { paints.line(c, box(place.left, place.top, place.right, place.bottom), it) }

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
        fun straight(at: Float, over: Boolean) = Path().apply { if (over) { moveTo(at, place.top); lineTo(at, place.bottom) } else { moveTo(place.left, at); lineTo(place.right, at) } }
        chart.valueAxis.fine?.let { g ->
            val step = chart.valueAxis.fineStep?.takeIf { it > 0 && (scale.to - scale.from) / it < 200 } ?: (scale.step / 5)
            for (k in 0..((scale.to - scale.from) / step + 0.01).toInt()) paints.line(c, straight(value(scale.from + k * step, scale, chart.valueAxis), onSide), g)
        }
        if (across == null) chart.categoryAxis.grid?.let { g -> for (k in 0..n) paints.line(c, straight(if (onSide) place.top + place.height() / n * k else place.left + place.width() / n * k, !onSide), g) }
        for ((k, s) in scale.steps.withIndex()) {
            val at = value(s, scale, chart.valueAxis)
            chart.valueAxis.grid?.let { g -> paints.line(c, straight(at, onSide), g) }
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
        marks(c, chart, scale, across, place, n, onSide, zero) { value(it, scale, chart.valueAxis) }
        sheet?.draw(c, place, place.bottom + if (onSide && valueShown) values[0].height * 1.3f else 0f)
        if (!namesShown || sheet != null && !onSide) return
        if (across != null) {
            names.forEachIndexed { k, w -> w.draw(c, place.left + along(across.share(across.steps[k]).toFloat(), back) * place.width(), place.bottom + w.height * 0.8f) }
            return
        }
        val high = names[0].height
        // Where the names would lie on each other, some are left out.
        val every = max(1, ceil(high * (if (turned != 0f) 1.1f else 1f) / slot).toInt()).let { if (onSide || turned != 0f) it else 1 }
        for (i in 0 until n step every) when {
            onSide -> names[i].cut(max(before, 20f), chart.categoryAxis.text).draw(c, place.left - 5f, middle(i), 1)
            wrapped != null -> wrapped[i].forEachIndexed { k, w -> w.draw(c, middle(i), place.bottom + high * (k + 0.75f)) }
            turned != 0f -> names[i].cut(place.height() * 0.6f, chart.categoryAxis.text).draw(c, middle(i) + 2f, place.bottom + high * 0.5f + 2f, 1, turned)
            else -> names[i].draw(c, middle(i), place.bottom + high * 0.8f)
        }
    }

    /** The short lines at the steps of the axes. */
    private fun marks(c: Canvas, chart: SlideChart, scale: SlideChart.Scale, across: SlideChart.Scale?, place: RectF, n: Int, onSide: Boolean, zero: Float, value: (Double) -> Float) {
        fun mark(a: SlideChart.Axis, at: Float, from: Float, over: Boolean, outside: Float) {
            val line = a.line ?: return
            val p = from + if (a.ticks.first) outside * MARK else 0f
            val q = from - if (a.ticks.second) outside * MARK else 0f
            if (p != q) paints.line(c, Path().apply { if (over) { moveTo(at, p); lineTo(at, q) } else { moveTo(p, at); lineTo(q, at) } }, line)
        }
        if (chart.valueAxis.shown) for (s in scale.steps) value(s).let { if (onSide) mark(chart.valueAxis, it, place.bottom, true, 1f) else mark(chart.valueAxis, it, place.left, false, -1f) }
        if (!chart.categoryAxis.shown) return
        if (across != null) for (s in across.steps) mark(chart.categoryAxis, place.left + across.share(s).toFloat() * place.width(), zero, true, 1f)
        else for (k in 0..n) if (onSide) mark(chart.categoryAxis, place.top + place.height() / n * k, zero, false, -1f) else mark(chart.categoryAxis, place.left + place.width() / n * k, zero, true, 1f)
    }

    /** The values of a chart in a table below it: a column for each name at the axis and a row for each series. */
    private inner class Sheet(private val chart: SlideChart, private val table: SlideChart.Table, private val n: Int) {
        private val rows = chart.groups.flatMap { it.series }
        private val heads = rows.map { Words(it.name, table.text) }
        private val line = heads.maxOf { it.height } * 1.25f
        private val key = if (table.keys) 14f else 0f

        val height = line * (rows.size + 1)
        /** How wide the names of the series are. */
        val stub = heads.maxOf { it.width } + key + 6f

        fun draw(c: Canvas, place: RectF, top: Float) {
            val wide = place.width() / n
            for (i in 0 until n) {
                val x = place.left + wide * (i + 0.5f)
                Words(chart.categories.getOrElse(i) { "${i + 1}" }, table.text).cut(wide, table.text).draw(c, x, top + line / 2)
                rows.forEachIndexed { k, s -> s.values.getOrNull(i)?.let { Words(SlideChart.number(it, s.format), table.text).cut(wide, table.text).draw(c, x, top + line * (k + 1.5f)) } }
            }
            heads.forEachIndexed { k, w ->
                val y = top + line * (k + 1.5f)
                if (table.keys) rows[k].let { s -> key(c, Entry("", s.fill.takeIf { s.stroke == null || !s.marker && s.points.isEmpty() && s.fill != null }, null, null), place.left - stub + 3f, y, 6f) }
                w.draw(c, place.left - stub + key + 3f, y, -1)
            }
            val pen = table.line ?: return
            fun line(x: Float, y: Float, x2: Float, y2: Float) = paints.line(c, Path().apply { moveTo(x, y); lineTo(x2, y2) }, pen)
            val low = top + height
            if (table.rows) for (k in 1..rows.size) line(place.left - stub, top + line * k, place.right, top + line * k)
            if (table.columns) for (i in 1 until n) line(place.left + wide * i, top, place.left + wide * i, low)
            if (table.columns) line(place.left, top, place.left, low)
            if (table.outline) { line(place.left, top, place.right, top); line(place.right, top, place.right, low); line(place.left - stub, low, place.right, low); line(place.left - stub, top + line, place.left - stub, low) }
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
            (if (i in s.edges) s.edges[i] else s.stroke)?.let { paints.line(c, path, it) }
            c.restore()
            val l = s.label(i) ?: continue
            val w = Tag(l, label(l, s, i, chart.categories.getOrNull(i).orEmpty(), null))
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
        if (s.labels == null) return
        val shown = s.values.indices.filter { s.values[it] != null }
        for ((k, i) in shown.withIndex()) {
            val (x, y) = spots.getOrNull(k) ?: continue
            val l = s.label(i) ?: continue
            val w = Tag(l, label(l, s, i, chart.categories.getOrNull(i).orEmpty(), null))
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
        const val MARK = 3f
        /** The room above and below a title, as a share of the height of the chart. */
        const val AIR = 0.02f
        /** How high the side of a pie is, as a share of its radius. */
        const val WALL = 0.25f
        val PILED = setOf(Kind.COLUMN, Kind.BAR, Kind.AREA)
        const val FINE = 10f
        val GRAY = Palette.mix(0xFF000000, 0xFFFFFFFF, 0.35).toInt()
    }
}
