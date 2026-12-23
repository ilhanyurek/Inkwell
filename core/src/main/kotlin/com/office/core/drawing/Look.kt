package com.office.core.drawing

import com.office.core.xml.XmlElement

/** What an area is painted with. */
sealed class Fill {
    /** Nothing, where something else would be painted otherwise. */
    data object None : Fill()

    data class Solid(val color: Long) : Fill()

    /** Colours that turn into each other. [stops] are places from 0 to 1 with their colours. */
    data class Gradient(
        val stops: List<Pair<Float, Long>>,
        val kind: Kind = Kind.LINEAR,
        /** The way the colours go, in degrees clockwise from left to right. */
        val angle: Float = 0f,
        /** The angle is that of a square, pulled to the size of the shape. */
        val scaled: Boolean = false,
        /** The middle that the colours go out from, as shares of the shape. */
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
    ) : Fill() {
        enum class Kind { LINEAR, ROUND, RECTANGLE }
    }

    /** A picture that fills the shape, cut and pulled as [cut] and [inset] say, or laid side by side when there is a [tile]. */
    class Image(
        val image: ByteArray, val path: String, val cut: Edges = Edges.NONE, val inset: Edges = Edges.NONE, val tile: Tile? = null, val changes: PictureChanges = PictureChanges(),
    ) : Fill() {
        override fun equals(other: Any?) = other is Image && other.path == path && other.cut == cut && other.inset == inset && other.tile == tile && other.changes == changes
        override fun hashCode() = path.hashCode()
    }

    /** What the slide itself is painted with, as if there was a hole in everything that lies between. */
    data object Behind : Fill()

    /** Dots or lines in the colour [front] on [back]. */
    data class Pattern(val name: String, val front: Long, val back: Long) : Fill()

    /** The one colour that says most about this. */
    val main: Long? get() = when (this) {
        None, Behind, is Image -> null
        is Solid -> color
        is Gradient -> if (stops.isEmpty()) null else stops[stops.size / 2].second
        is Pattern -> Palette.mix(back, front, 0.5)
    }
}

/** Shares of the size of something, measured inwards from its edges. */
data class Edges(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f) {
    val none: Boolean get() = this == NONE

    companion object {
        val NONE = Edges()

        internal fun read(el: XmlElement?): Edges {
            if (el == null) return NONE
            fun share(n: String) = el.attr(n)?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100) else v.toFloatOrNull()?.div(100000) } ?: 0f
            return Edges(share("l"), share("t"), share("r"), share("b"))
        }
    }
}

/** Offsets are in EMU, scales are factors; [mirror] is "x", "y", "xy" or empty. */
data class Tile(val x: Long, val y: Long, val scaleX: Float, val scaleY: Float, val mirror: String, val from: String)

/** What is done to the colours of a picture: how much of it is seen, grey, brightness and contrast (-1 to 1) and two colours in place of its own. */
data class PictureChanges(
    val opacity: Float = 1f, val gray: Boolean = false, val brightness: Float = 0f, val contrast: Float = 0f, val duotone: Pair<Long, Long>? = null,
    /** Everything darker than this share turns black, everything else white. */
    val blackBelow: Float? = null,
    /** The colour that is seen through. */
    val clear: Long? = null,
) {
    val none: Boolean get() = this == NONE

    companion object { private val NONE = PictureChanges() }
}

/** The tip of a line. Sizes are multiples of the width of the line: 2, 3 or 5 in most formats. */
data class Tip(val kind: Kind, val width: Int = 3, val length: Int = 3) {
    enum class Kind { TRIANGLE, STEALTH, DIAMOND, OVAL, ARROW }
}

/** A line around a shape or between two places. */
data class Stroke(
    val widthPt: Float,
    val color: Long,
    /** Name of the pattern of dots and dashes, such as "dash" or "sysDot"; null for a line without gaps. */
    val dash: String? = null,
    val round: Boolean = false,
    val miter: Boolean = false,
    val start: Tip? = null,
    val end: Tip? = null,
    /** Dashes and gaps that have no name, in place of [dash]. */
    val pattern: List<Float> = emptyList(),
) {
    /** Lengths of the dashes and the gaps between them as multiples of the width of the line. */
    val dashes: List<Float> get() = pattern.ifEmpty { DASHES[dash] ?: emptyList() }

    companion object {
        val DASHES = mapOf(
            "dot" to listOf(1f, 3f), "dash" to listOf(4f, 3f), "lgDash" to listOf(8f, 3f), "dashDot" to listOf(4f, 3f, 1f, 3f),
            "lgDashDot" to listOf(8f, 3f, 1f, 3f), "lgDashDotDot" to listOf(8f, 3f, 1f, 3f, 1f, 3f), "sysDash" to listOf(3f, 1f), "sysDot" to listOf(1f, 1f),
            "sysDashDot" to listOf(3f, 1f, 1f, 1f), "sysDashDotDot" to listOf(3f, 1f, 1f, 1f, 1f, 1f),
        )
    }
}

/** What a shape throws behind itself; lengths are in points. */
data class Shadow(
    val color: Long, val blurPt: Float, val rightPt: Float, val downPt: Float,
    /** How large it is next to the shape. */
    val wide: Float = 1f, val high: Float = 1f,
    /** How far it leans to the side: the way that a point moves for every one that it is away from [from]. */
    val leanX: Float = 0f, val leanY: Float = 0f,
    /** The place of the shape that stays where it is: "t", "b", "l", "r", two of them or "ctr". */
    val from: String = "b",
) {
    /** It has another form than the shape. */
    val lies: Boolean get() = wide != 1f || high != 1f || leanX != 0f || leanY != 0f
}

/** The outside of a shape. */
data class ShapeLook(val geometry: Geometry = Geometry.RECT, val fill: Fill? = null, val stroke: Stroke? = null, val shadow: Shadow? = null) {
    /** There is something to see even without text. */
    val visible: Boolean get() = fill != null || stroke != null

    companion object { val NONE = ShapeLook() }
}
