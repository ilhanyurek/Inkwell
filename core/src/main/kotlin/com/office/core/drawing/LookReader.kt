package com.office.core.drawing

import com.office.core.xml.XmlElement
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Reads fills, lines and shadows; [picture] finds a picture by the id a part has for it. */
internal class LookReader(val palette: Palette, private val picture: (String) -> Pair<ByteArray, String>?) {

    fun with(own: Long?) = LookReader(palette.with(own), picture)

    /** The fill among the children of [holder]; null when it says nothing about that. [group] is what the group around the shape is filled with. */
    fun fill(holder: XmlElement?, group: Fill? = null): Fill? = holder?.elements?.firstNotNullOfOrNull { of(it, group) }

    /** The fill that [el] itself is. */
    fun of(el: XmlElement, group: Fill? = null): Fill? = when (el.localName) {
        "noFill" -> Fill.None
        "solidFill" -> palette.inside(el)?.let { Fill.Solid(it) } ?: Fill.None
        // Without colours it is that of the style.
        "gradFill" -> gradient(el)
        // Without a word about its size a picture is laid side by side.
        "blipFill" -> image(el, if (el.child("stretch") == null) Tile(0, 0, 1f, 1f, "", "tl") else null) ?: Fill.None
        "pattFill" -> Fill.Pattern(el.attr("prst") ?: "pct50", palette.inside(el.child("fgClr")) ?: 0xFF000000, palette.inside(el.child("bgClr")) ?: 0xFFFFFFFF)
        "grpFill" -> group ?: Fill.None
        else -> null
    }

    private fun gradient(el: XmlElement): Fill? {
        val stops = el.child("gsLst")?.children("gs").orEmpty()
            .mapNotNull { gs -> palette.inside(gs)?.let { ((gs.attr("pos")?.removeSuffix("%")?.toFloatOrNull() ?: 0f) / if (gs.attr("pos")?.endsWith("%") == true) 100f else 100000f).coerceIn(0f, 1f) to it } }
            .sortedBy { it.first }
        if (stops.isEmpty()) return null
        if (stops.size == 1) return Fill.Solid(stops[0].second)
        el.child("path")?.let { p ->
            val to = Edges.read(p.child("fillToRect"))
            // The colours of the file begin in the middle.
            return Fill.Gradient(
                stops, if (p.attr("path") == "circle") Fill.Gradient.Kind.ROUND else Fill.Gradient.Kind.RECTANGLE,
                centerX = ((to.left + 1 - to.right) / 2).coerceIn(0f, 1f), centerY = ((to.top + 1 - to.bottom) / 2).coerceIn(0f, 1f),
            )
        }
        val lin = el.child("lin")
        return Fill.Gradient(stops, angle = (lin?.attr("ang")?.toFloatOrNull() ?: 0f) / 60000f, scaled = lin?.attr("scaled").yes())
    }

    fun image(el: XmlElement, otherwise: Tile? = null): Fill.Image? {
        val blip = el.child("blip") ?: return null
        val (bytes, path) = (blip.attr("r:embed") ?: blip.attr("embed"))?.let(picture) ?: return null
        val tile = el.child("tile")?.let { t ->
            Tile(
                t.attr("tx")?.toLongOrNull() ?: 0L, t.attr("ty")?.toLongOrNull() ?: 0L,
                (t.attr("sx")?.toFloatOrNull() ?: 100000f) / 100000f, (t.attr("sy")?.toFloatOrNull() ?: 100000f) / 100000f,
                t.attr("flip")?.takeIf { it != "none" }.orEmpty(), t.attr("algn") ?: "tl",
            )
        } ?: otherwise
        return Fill.Image(bytes, path, Edges.read(el.child("srcRect")), Edges.read(el.path("stretch", "fillRect")), tile, changes(blip))
    }

    private fun changes(blip: XmlElement): PictureChanges {
        var c = PictureChanges()
        fun share(e: XmlElement, n: String) = (e.attr(n)?.removeSuffix("%")?.toFloatOrNull() ?: 0f) / if (e.attr(n)?.endsWith("%") == true) 100f else 100000f
        for (e in blip.elements) c = when (e.localName) {
            "alphaModFix" -> c.copy(opacity = if (e.attr("amt") == null) 1f else share(e, "amt").coerceIn(0f, 1f))
            "grayscl" -> c.copy(gray = true)
            "lum" -> c.copy(brightness = share(e, "bright"), contrast = share(e, "contrast"))
            "biLevel" -> c.copy(blackBelow = share(e, "thresh"))
            "clrChange" -> palette.inside(e.child("clrFrom"))?.takeIf { (palette.inside(e.child("clrTo")) ?: 0L) ushr 24 == 0L }?.let { c.copy(clear = it) } ?: c
            "duotone" -> e.elements.mapNotNull(palette::color).let { if (it.size >= 2) c.copy(duotone = it[0] to it[1]) else c }
            else -> c
        }
        return c
    }

    /** What a file says about a line; null where it says nothing. */
    class Line(
        val width: Float? = null, val fill: Fill? = null, val dash: String? = null, val round: Boolean? = null, val miter: Boolean? = null,
        val start: Tip? = null, val end: Tip? = null, private val startSaid: Boolean = false, private val endSaid: Boolean = false, private val pattern: List<Float> = emptyList(),
    ) {
        fun over(b: Line?) = if (b == null) this else Line(
            width ?: b.width, fill ?: b.fill, dash ?: b.dash, round ?: b.round, miter ?: b.miter,
            if (startSaid) start else b.start, if (endSaid) end else b.end, startSaid || b.startSaid, endSaid || b.endSaid, if (dash != null) pattern else b.pattern,
        )

        fun stroke(): Stroke? {
            val color = fill?.main ?: return null
            if (color ushr 24 == 0L) return null
            return Stroke(width ?: 0.75f, color, dash?.takeIf { it != "solid" }, round == true, miter == true, start, end, pattern)
        }
    }

    fun line(ln: XmlElement?): Line? {
        if (ln == null) return null
        val head = ln.child("headEnd")
        val tail = ln.child("tailEnd")
        val own = ln.child("custDash")?.children("ds").orEmpty().flatMap { ds -> listOf("d", "sp").map { n -> ds.attr(n)?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100) else v.toFloatOrNull()?.div(100000) } ?: 1f } }
        val dash = ln.child("prstDash")?.attr("val") ?: ln.child("custDash")?.let { "dash" }
        return Line(
            ln.attr("w")?.toFloatOrNull()?.div(EMU_PER_POINT), fill(ln), dash,
            ln.attr("cap")?.let { it == "rnd" }, if (ln.child("miter") != null) true else if (ln.child("round") != null || ln.child("bevel") != null) false else null,
            tip(head), tip(tail), head != null, tail != null, own,
        )
    }

    private fun tip(el: XmlElement?): Tip? {
        val kind = when (el?.attr("type")) {
            "triangle" -> Tip.Kind.TRIANGLE
            "stealth" -> Tip.Kind.STEALTH
            "diamond" -> Tip.Kind.DIAMOND
            "oval" -> Tip.Kind.OVAL
            "arrow" -> Tip.Kind.ARROW
            else -> return null
        }
        fun size(n: String) = when (el.attr(n)) { "sm" -> 2; "lg" -> 5; else -> 3 }
        return Tip(kind, size("w"), size("len"))
    }

    /** The shadow among the effects of [holder]. */
    fun shadow(holder: XmlElement?): Shadow? {
        val s = holder?.child("effectLst")?.child("outerShdw") ?: return null
        val color = palette.inside(s) ?: return null
        val far = (s.attr("dist")?.toDoubleOrNull() ?: 0.0) / EMU_PER_POINT
        val way = (s.attr("dir")?.toDoubleOrNull() ?: 0.0) / 60000 * PI / 180
        fun size(n: String) = s.attr(n)?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100f) else v.toFloatOrNull()?.div(100000f) } ?: 1f
        fun lean(n: String) = tan((s.attr(n)?.toDoubleOrNull() ?: 0.0) / 60000 * PI / 180).toFloat().coerceIn(-10f, 10f)
        return Shadow(
            color, (s.attr("blurRad")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT, (far * cos(way)).toFloat(), (far * sin(way)).toFloat(),
            size("sx"), size("sy"), lean("kx"), lean("ky"), s.attr("algn") ?: "b",
        )
    }

    /** What the style of a shape makes of its fill, line and shadow. */
    fun styleFill(style: XmlElement?): Fill? {
        val ref = style?.child("fillRef") ?: return null
        return themeFill(ref.attr("idx")?.toIntOrNull() ?: 0, palette.inside(ref))
    }

    /** Fill number [index] of the theme; those from 1001 on are for backgrounds. */
    fun themeFill(index: Int, color: Long?): Fill? {
        val el = (if (index > 1000) palette.theme.backgrounds.getOrNull(index - 1001) else palette.theme.fills.getOrNull(index - 1))
            ?: return if (index % 1000 == 0) Fill.None else color?.let { Fill.Solid(it) }
        return LookReader(palette.with(color), palette.theme.picture).of(el)
    }

    fun styleLine(style: XmlElement?): Line? {
        val ref = style?.child("lnRef") ?: return null
        val index = ref.attr("idx")?.toIntOrNull() ?: 0
        if (index == 0) return Line(fill = Fill.None)
        val color = palette.inside(ref)
        return with(color).line(palette.theme.lines.getOrNull(index - 1)) ?: Line(fill = color?.let { Fill.Solid(it) })
    }

    fun styleShadow(style: XmlElement?): Shadow? {
        val ref = style?.child("effectRef") ?: return null
        return with(palette.inside(ref)).shadow(palette.theme.effects.getOrNull((ref.attr("idx")?.toIntOrNull() ?: 0) - 1))
    }

    companion object {
        const val EMU_PER_POINT = 12700f
    }
}

/** How the file format writes that something is so. */
internal fun String?.yes(): Boolean = this == "1" || this == "true" || this == "on"
