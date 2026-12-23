package com.office.core.odf

import com.office.core.drawing.Edges
import com.office.core.drawing.Fill
import com.office.core.drawing.Palette
import com.office.core.drawing.PictureChanges
import com.office.core.drawing.PictureSize
import com.office.core.drawing.Shadow
import com.office.core.drawing.StarGradient
import com.office.core.drawing.Stroke
import com.office.core.drawing.Tile
import com.office.core.drawing.Tip
import com.office.core.xml.XmlElement
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Turns what the styles of an OpenDocument file say about areas, lines, shadows and pictures into what is drawn. Lengths are in points. */
internal class OdfLooks(private val book: OdfBook) {

    /** What an area [w] wide and [h] high is painted with. [group] is where the style says it: slides have it among other properties than shapes. */
    fun fill(look: OdfLook, w: Double, h: Double, master: Boolean, group: String = "graphic-properties", plain: String? = null): Fill? {
        fun said(n: String) = look.get(group, n)
        if (said("loext:fill-use-slide-background") == "true") return Fill.Behind
        val alpha = percent(said("draw:opacity")) ?: 1.0
        val clear = book.find("opacity", said("draw:opacity-name"), master)
        val color = color(said("draw:fill-color"))
        val made = when (said("draw:fill") ?: plain) {
            "solid" -> Fill.Solid(color ?: 0xFF729FCF)
            "gradient" -> book.find("gradient", said("draw:fill-gradient-name"), master)?.let { gradient(it, w, h) } ?: color?.let { Fill.Solid(it) }
            "hatch" -> book.find("hatch", said("draw:fill-hatch-name"), master)?.let { hatch(it, if (said("draw:fill-hatch-solid") == "true") color ?: 0L else 0L) }
            "bitmap" -> image(::said, w, h, master, alpha)
            else -> null
        } ?: return null
        return if (clear != null && made !is Fill.Image) seenThrough(made, clear, w, h) else if (alpha < 1) faded(made, alpha) else made
    }

    private fun faded(f: Fill, share: Double): Fill = when (f) {
        is Fill.Solid -> f.copy(color = fade(f.color, share))
        is Fill.Gradient -> f.copy(stops = f.stops.map { (at, c) -> at to fade(c, share) })
        is Fill.Pattern -> f.copy(front = fade(f.front, share), back = fade(f.back, share))
        else -> f
    }

    private fun fade(color: Long, share: Double): Long = color and 0xFFFFFF or ((color ushr 24) * share).roundToInt().toLong().coerceIn(0, 255).shl(24)

    /** A fill that one can see through more and more, the way another gradient says. */
    private fun seenThrough(f: Fill, clear: XmlElement, w: Double, h: Double): Fill {
        val shares = gradient(clear, w, h)
        fun share(at: Float) = share(shares.stops, at)
        return when (f) {
            is Fill.Solid -> shares.copy(stops = shares.stops.map { (at, c) -> at to fade(f.color, (c and 0xFF) / 255.0) })
            // Only one direction can be kept, that of the colours.
            is Fill.Gradient -> f.copy(stops = (f.stops.map { it.first } + shares.stops.map { it.first }).distinct().sorted().map { at -> at to fade(share(f.stops, at), (share(at) and 0xFF) / 255.0) })
            else -> f
        }
    }

    private fun share(stops: List<Pair<Float, Long>>, at: Float): Long {
        val next = stops.firstOrNull { it.first >= at } ?: return stops.last().second
        val before = stops.lastOrNull { it.first <= at } ?: return next.second
        return if (next.first == before.first) next.second else Palette.mix(before.second, next.second, ((at - before.first) / (next.first - before.first)).toDouble())
    }

    /** Colours that turn into each other. For [XmlElement]s that say how much is seen, white stands for everything and black for nothing. */
    fun gradient(g: XmlElement, w: Double, h: Double): Fill.Gradient {
        fun end(color: String, strength: String, share: String): Long {
            percent(g.attr(share))?.let { v -> val n = (v * 255).roundToInt().toLong(); return 0xFF000000 or (n shl 16) or (n shl 8) or n }
            return Palette.mix(0xFF000000, color(g.attr(color)) ?: 0xFF000000, percent(g.attr(strength)) ?: 1.0)
        }
        val own = g.children("gradient-stop").mapNotNull { s ->
            val at = s.attr("svg:offset")?.toFloatOrNull() ?: return@mapNotNull null
            val share = s.attr("svg:stop-opacity")?.toDoubleOrNull()?.let { (it * 255).roundToInt().toLong() }
            at to (share?.let { 0xFF000000 or (it shl 16) or (it shl 8) or it } ?: color(s.attr("loext:color-value")) ?: return@mapNotNull null)
        }.sortedBy { it.first }
        val stops = own.ifEmpty { listOf(0f to end("draw:start-color", "draw:start-intensity", "draw:start"), 1f to end("draw:end-color", "draw:end-intensity", "draw:end")) }
        val border = (percent(g.attr("draw:border")) ?: 0.0).coerceIn(0.0, 1.0).toFloat()
        fun middle(name: String) = (percent(g.attr(name)) ?: 0.5).coerceIn(0.0, 1.0)
        return StarGradient.of(g.attr("draw:style"), angle(g.attr("draw:angle")), border, middle("draw:cx"), middle("draw:cy"), stops, w, h)
    }

    private fun hatch(h: XmlElement, back: Long): Fill {
        val color = color(h.attr("draw:color")) ?: 0xFF000000
        val near = (Odf.toPt(h.attr("draw:distance")) ?: 3f) < 4.5f
        val turn = angle(h.attr("draw:rotation")).mod(180.0)
        val way = ((turn + 22.5) / 45).toInt() % 4
        val name = if (h.attr("draw:style") == "single") when (way) {
            0 -> if (near) "ltHorz" else "horz"
            1 -> if (near) "ltUpDiag" else "upDiag"
            2 -> if (near) "ltVert" else "vert"
            else -> if (near) "ltDnDiag" else "dnDiag"
        } else if (way % 2 == 0) { if (near) "smGrid" else "lgGrid" } else if (near) "smCheck" else "diagCross"
        return Fill.Pattern(name, color, back)
    }

    private fun image(said: (String) -> String?, w: Double, h: Double, master: Boolean, alpha: Double): Fill? {
        val el = book.find("fill-image", said("draw:fill-image-name"), master) ?: return null
        val href = el.attr("xlink:href")
        val bytes = book.bytes(href) ?: binary(el) ?: return null
        val path = href?.let(book::path) ?: "Pictures/${el.attr("draw:name")}.png"
        val changes = PictureChanges(opacity = alpha.toFloat())
        val repeat = said("style:repeat") ?: "repeat"
        val real = PictureSize.of(bytes)
        if (repeat == "stretch" || real == null || w <= 0 || h <= 0) return Fill.Image(bytes, path, changes = changes)
        fun size(n: String, full: Double, own: Double): Double = said(n)?.let { v -> percent(v)?.times(full) ?: Odf.toPt(v)?.toDouble() }?.takeIf { it > 0 } ?: own
        val wide = size("draw:fill-image-width", w, real.widthPt)
        val high = size("draw:fill-image-height", h, real.heightPt)
        val from = when (said("draw:fill-image-ref-point")) {
            "top-left" -> "tl"; "top" -> "t"; "top-right" -> "tr"; "left" -> "l"; "right" -> "r"; "bottom-left" -> "bl"; "bottom" -> "b"; "bottom-right" -> "br"; else -> "ctr"
        }
        if (repeat == "no-repeat") {
            val left = (if ('l' in from) 0.0 else if (from.endsWith("r") && from != "ctr") w - wide else (w - wide) / 2) / w
            val top = (if (from.startsWith("t")) 0.0 else if (from.startsWith("b")) h - high else (h - high) / 2) / h
            return Fill.Image(bytes, path, inset = Edges(left.toFloat(), top.toFloat(), (1 - left - wide / w).toFloat(), (1 - top - high / h).toFloat()), changes = changes)
        }
        val x = (percent(said("draw:fill-image-ref-point-x")) ?: 0.0) * wide * 12700
        val y = (percent(said("draw:fill-image-ref-point-y")) ?: 0.0) * high * 12700
        return Fill.Image(bytes, path, tile = Tile(x.toLong(), y.toLong(), (wide / (real.width * 0.75)).toFloat(), (high / (real.height * 0.75)).toFloat(), "", from), changes = changes)
    }

    /** A picture that stands in the text of the file. */
    fun binary(el: XmlElement): ByteArray? = el.child("binary-data")?.text()?.let { runCatching { Base64.getMimeDecoder().decode(it) }.getOrNull() }?.takeIf { it.isNotEmpty() }

    fun stroke(look: OdfLook, master: Boolean, plain: String? = null): Stroke? {
        val kind = (look.graphic("draw:stroke") ?: plain).takeIf { it == "solid" || it == "dash" } ?: return null
        // A line without a width is as thin as a line can be.
        val width = Odf.toPt(look.graphic("svg:stroke-width"))?.takeIf { it > 0.2f } ?: HAIRLINE
        val color = fade(color(look.graphic("svg:stroke-color")) ?: 0xFF000000, percent(look.graphic("svg:stroke-opacity")) ?: 1.0)
        if (color ushr 24 == 0L) return null
        val dash = if (kind == "dash") book.find("stroke-dash", look.graphic("draw:stroke-dash"), master) else null
        return Stroke(
            width, color, round = look.graphic("svg:stroke-linecap") == "round" || dash?.attr("draw:style") == "round", miter = look.graphic("draw:stroke-linejoin") == "miter",
            start = tip(look, "start", width, master), end = tip(look, "end", width, master), pattern = dash?.let { dashes(it, width) }.orEmpty(),
        )
    }

    private fun dashes(d: XmlElement, width: Float): List<Float> {
        fun length(n: String) = d.attr(n)?.let { v -> percent(v)?.toFloat() ?: Odf.toPt(v)?.div(width) }?.takeIf { it > 0.01f }
        val gap = length("draw:distance") ?: 1f
        val out = ArrayList<Float>()
        for (n in 1..2) repeat((d.attr("draw:dots$n")?.toIntOrNull() ?: 0).coerceIn(0, 12)) { out += length("draw:dots$n-length") ?: 1f; out += gap }
        return out
    }

    private fun tip(look: OdfLook, end: String, width: Float, master: Boolean): Tip? {
        val name = look.graphic("draw:marker-$end")?.takeIf { it.isNotEmpty() } ?: return null
        val marker = book.find("marker", name, master) ?: return null
        val called = ((marker.attr("draw:display-name") ?: name) + " " + name).lowercase()
        val kind = when {
            "oval" in called || "circle" in called -> Tip.Kind.OVAL
            "diamond" in called || "square" in called -> Tip.Kind.DIAMOND
            "stealth" in called || "concave" in called -> Tip.Kind.STEALTH
            "open" in called || "line arrow" in called || "dimension" in called -> Tip.Kind.ARROW
            else -> Tip.Kind.TRIANGLE
        }
        val box = marker.attr("svg:viewBox")?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
        // Tips are counted in widths of the line, of which thin ones have a least.
        val wide = (Odf.toPt(look.graphic("draw:marker-$end-width")) ?: 8.5f) / max(width, 1.5f)
        fun times(v: Float) = v.roundToInt().coerceIn(2, 40)
        return Tip(kind, times(wide), times(wide * if (box == null) 1.5f else box[3] / box[2]))
    }

    /** Whether text without a colour is white on what is painted with [fill], and black elsewhere. */
    fun dark(fill: Fill?): Boolean {
        val color = when (fill) {
            is Fill.Gradient -> if (fill.stops.isEmpty()) null else Palette.mix(fill.stops.first().second, fill.stops.last().second, 0.5)
            is Fill.Image -> tone(fill)
            else -> fill?.main
        } ?: return false
        // The usual blue of shapes counts as light although it is not.
        return OdfParagraphs.luminance(color) <= if (color and 0xFFFFFF == 0x729FCFL) 62 else 156
    }

    private val tones = HashMap<String, Long?>()

    /** What a picture looks like from far away. */
    fun tone(fill: Fill.Image): Long? = tones.getOrPut(fill.path) { PictureSize.tone?.invoke(fill.image) }

    fun shadow(look: OdfLook): Shadow? {
        if (look.graphic("draw:shadow") != "visible") return null
        val color = fade(color(look.graphic("draw:shadow-color")) ?: 0xFF808080, percent(look.graphic("draw:shadow-opacity")) ?: 1.0)
        return Shadow(color, Odf.toPt(look.graphic("loext:shadow-blur")) ?: 0f, Odf.toPt(look.graphic("draw:shadow-offset-x")) ?: 8.5f, Odf.toPt(look.graphic("draw:shadow-offset-y")) ?: 8.5f)
    }

    /** What is done to the colours of a picture. */
    fun changes(look: OdfLook): PictureChanges {
        val mode = look.graphic("draw:color-mode")
        val faint = mode == "watermark"
        return PictureChanges(
            opacity = (percent(look.graphic("draw:image-opacity")) ?: percent(look.graphic("draw:opacity")) ?: 1.0).coerceIn(0.0, 1.0).toFloat(), gray = mode == "greyscale",
            brightness = ((percent(look.graphic("draw:luminance")) ?: 0.0) + if (faint) 0.5 else 0.0).coerceIn(-1.0, 1.0).toFloat(),
            contrast = ((percent(look.graphic("draw:contrast")) ?: 0.0) - if (faint) 0.7 else 0.0).coerceIn(-1.0, 1.0).toFloat(),
            blackBelow = if (mode == "mono") 0.5f else null,
        )
    }

    /** What is cut off at the edges of a picture, as shares of it: the file has lengths from the top on, clockwise. */
    fun cut(look: OdfLook, picture: ByteArray): Edges {
        val sides = look.graphic("fo:clip")?.substringAfter("rect(", "")?.substringBefore(')')?.split(Regex("[\\s,]+"))?.filter { it.isNotEmpty() }?.map { Odf.toPt(it) ?: 0f }
        if (sides == null || sides.size != 4 || sides.all { abs(it) < 0.05f }) return Edges.NONE
        val real = PictureSize.of(picture) ?: return Edges.NONE
        return Edges((sides[3] / real.widthPt).toFloat(), (sides[0] / real.heightPt).toFloat(), (sides[1] / real.widthPt).toFloat(), (sides[2] / real.heightPt).toFloat())
    }

    companion object {
        const val HAIRLINE = 0.75f

        fun color(v: String?): Long? = v?.takeIf { it.startsWith("#") && it.length == 7 }?.substring(1)?.toLongOrNull(16)?.or(0xFF000000)

        fun percent(v: String?): Double? = v?.trim()?.takeIf { it.endsWith("%") }?.dropLast(1)?.trim()?.toDoubleOrNull()?.div(100)

        /** Degrees; numbers alone are tenths of them. */
        fun angle(v: String?): Double {
            val t = v?.trim() ?: return 0.0
            return when {
                t.endsWith("deg") -> t.dropLast(3).toDoubleOrNull()
                t.endsWith("grad") -> t.dropLast(4).toDoubleOrNull()?.times(0.9)
                t.endsWith("rad") -> t.dropLast(3).toDoubleOrNull()?.times(180 / PI)
                else -> t.toDoubleOrNull()?.div(10)
            } ?: 0.0
        }
    }
}
