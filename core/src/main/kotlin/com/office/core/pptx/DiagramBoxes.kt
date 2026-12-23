package com.office.core.pptx

import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.drawing.Palette
import com.office.core.drawing.ShapeLook
import com.office.core.text.Alignment
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Shows a diagram of which a file has no drawing: a box for each of its main points, with what belongs to the point as a
 * list below it. [lists] is what the presentation says about text.
 */
internal class DiagramBoxes(private val palette: Palette, private val text: TextReader, private val lists: List<XmlElement?>) {

    fun boxes(model: XmlElement, frame: Frame): List<SlideShape> {
        val points = model.child("ptLst")?.children("pt").orEmpty().filter { it.attr("type").let { t -> t == null || t == "node" || t == "asst" || t == "doc" } }.associateBy { it.attr("modelId") }
        val children = model.child("cxnLst")?.children("cxn").orEmpty().filter { it.attr("type").let { t -> t == null || t == "parOf" } }
            .sortedBy { it.attr("srcOrd")?.toIntOrNull() ?: 0 }.groupBy({ it.attr("srcId") }, { it.attr("destId") })
        val root = points.entries.firstOrNull { it.value.attr("type") == "doc" }?.key
        val main = children[root].orEmpty().mapNotNull(points::get).ifEmpty { points.values.filter { it.attr("type") != "doc" } }
        if (main.isEmpty() || frame.width <= 0 || frame.height <= 0) return emptyList()

        // As many columns as make the boxes look best, which is a little wider than high.
        val columns = (1..main.size).minBy { n -> abs(frame.width.toDouble() / n / (frame.height / ceil(main.size.toDouble() / n)) - 1.6) + (n - main.size % n) % n * 0.05 }
        val rows = (main.size + columns - 1) / columns
        val gap = minOf(frame.width / columns, frame.height / rows) / 12
        val w = (frame.width - gap * (columns - 1)) / columns
        val h = (frame.height - gap * (rows - 1)) / rows
        val fill = palette.named("accent1")
        val look = ShapeLook(Geometry.preset("roundRect", mapOf("adj" to 8000.0)), fill?.let { Fill.Solid(it) })
        return main.mapIndexed { i, point ->
            val inRow = if (i / columns == rows - 1) main.size - columns * (rows - 1) else columns
            val x = frame.x + (w + gap) * (i % columns) + (columns - inRow) * (w + gap) / 2
            val seen = HashSet<String?>()
            fun below(id: String?, level: Int): List<SlideParagraph> = if (!seen.add(id) || level > 8) emptyList() else
                children[id].orEmpty().flatMap { child -> points[child]?.let { words(it, level) }.orEmpty() + below(child, level + 1) }
            val under = below(point.attr("modelId"), 1)
            SlideShape.TextBox(Frame(x, frame.y + (h + gap) * (i / columns), w, h), words(point, 0) + under, look, place = TextPlace(anchor = 1, shrinks = true))
        }
    }

    private fun words(point: XmlElement, level: Int): List<SlideParagraph> {
        val styles = TextStyles(listOf(if (level == 0) TITLE else LIST) + lists, palette)
        return text.paragraphs(point.child("t"), styles).filter { it.text.isNotBlank() }.map { p ->
            if (level == 0) p.copy(alignment = Alignment.CENTER) else p.copy(level = level, look = p.look.copy(indentLeft = 14f * level, firstLine = -14f))
        }
    }

    private companion object {
        val TITLE = style("<buNone/>", 2800)
        val LIST = style("<buChar char=\"•\"/>", 2000)

        fun style(bullet: String, size: Int) = XmlParser.parse("<lst><defPPr>$bullet<defRPr sz=\"$size\"><solidFill><schemeClr val=\"lt1\"/></solidFill></defRPr></defPPr></lst>")
    }
}
