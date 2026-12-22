package com.office.core.ink

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A rectangle on a page, in points from its top-left corner (y grows down). */
data class InkBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2
    val centerY: Float get() = (top + bottom) / 2

    fun intersects(o: InkBox): Boolean = left <= o.right && right >= o.left && top <= o.bottom && bottom >= o.top
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
    fun grow(d: Float): InkBox = InkBox(left - d, top - d, right + d, bottom + d)
    fun union(o: InkBox): InkBox = InkBox(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))

    companion object {
        /** The box around all [items]; null when there are none. */
        fun around(items: Iterable<InkItem>): InkBox? = items.map { it.bounds }.reduceOrNull(InkBox::union)
    }
}

/** A move, turn and even scaling of the page: x' = a·x − b·y + tx, y' = b·x + a·y + ty. */
data class Similarity(val a: Float, val b: Float, val tx: Float, val ty: Float) {
    val scale: Float get() = hypot(a, b)
    val angle: Float get() = atan2(b, a)

    fun x(px: Float, py: Float): Float = a * px - b * py + tx
    fun y(px: Float, py: Float): Float = b * px + a * py + ty

    /** This change first, then [o]. */
    fun then(o: Similarity): Similarity = Similarity(
        o.a * a - o.b * b, o.b * a + o.a * b,
        o.a * tx - o.b * ty + o.tx, o.b * tx + o.a * ty + o.ty,
    )

    companion object {
        val NONE = Similarity(1f, 0f, 0f, 0f)
        fun move(dx: Float, dy: Float) = Similarity(1f, 0f, dx, dy)

        /** Scales by [scale] and turns by [angle] (radians) around ([cx], [cy]). */
        fun about(cx: Float, cy: Float, scale: Float, angle: Float): Similarity {
            val a = scale * cos(angle)
            val b = scale * sin(angle)
            return Similarity(a, b, cx - a * cx + b * cy, cy - b * cx - a * cy)
        }
    }
}

/** Something on a page: handwriting, typed text or a picture. Items never change; edits make new ones. */
sealed class InkItem {
    abstract val bounds: InkBox
    abstract fun transformed(t: Similarity): InkItem

    /** The item in another colour; pictures stay as they are. */
    abstract fun recolored(rgb: Int): InkItem
}

/** The pens. The code is what files hold, so it must not change. */
enum class Pen(val code: Int) {
    /** Even line, whatever the pressure. */
    BALLPOINT(0),
    /** Thicker with pressure, thinner when fast, with pointed ends. */
    FOUNTAIN(1),
    /** Strongly follows the pressure, with long pointed ends. */
    BRUSH(2),
    /** A flat nib: thick or thin with the direction of the line. */
    CALLIGRAPHY(3),
    /** Grainy, wider when the pen is tilted. */
    PENCIL(4),
    /** Wide and see-through, under the writing. */
    HIGHLIGHTER(5),
    ;

    /** Pens whose line has one thickness. */
    val even: Boolean get() = this == BALLPOINT || this == HIGHLIGHTER

    companion object {
        fun of(code: Int): Pen = entries.firstOrNull { it.code == code } ?: BALLPOINT
    }
}

enum class Dash(val code: Int) {
    SOLID(0), DASHED(1), DOTTED(2);

    /** On and off lengths for a line [width] thick drawn with round ends; null for a solid line. */
    fun pattern(width: Float): FloatArray? = when (this) {
        SOLID -> null
        DASHED -> floatArrayOf(width * 3f + 1f, width * 2.4f + 1f)
        DOTTED -> floatArrayOf(0.01f, width * 2f + 0.5f)
    }

    companion object {
        fun of(code: Int): Dash = entries.firstOrNull { it.code == code } ?: SOLID
    }
}

/**
 * One line of a pen. [points] holds x, y and the thickness of the line there, three numbers per point, all in page
 * points: how the pen reacted to pressure and speed is settled when it is drawn, so a stroke looks the same forever.
 */
class Stroke(
    val pen: Pen,
    /** 0xRRGGBB. */
    val color: Int,
    /** The thickness chosen for the pen. */
    val width: Float,
    val points: FloatArray,
    /** Corners stay sharp: shapes made of straight lines. */
    val straight: Boolean = false,
    /** The line ends where it starts and may be filled. */
    val closed: Boolean = false,
    val dash: Dash = Dash.SOLID,
    /** Inside colour of a closed shape. */
    val fill: Int? = null,
) : InkItem() {

    init {
        require(points.isNotEmpty() && points.size % 3 == 0) { "A stroke needs points" }
    }

    val size: Int get() = points.size / 3
    fun x(i: Int): Float = points[3 * i]
    fun y(i: Int): Float = points[3 * i + 1]
    fun w(i: Int): Float = points[3 * i + 2]

    /** The line has the same thickness everywhere, so it can be drawn as a plain line. */
    val uniform: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val first = points[2]
        (1 until size).all { abs(w(it) - first) <= first * 0.004f }
    }

    override val bounds: InkBox by lazy(LazyThreadSafetyMode.PUBLICATION) {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (i in 0 until size) {
            val h = w(i) / 2
            l = min(l, x(i) - h); r = max(r, x(i) + h)
            t = min(t, y(i) - h); b = max(b, y(i) + h)
        }
        InkBox(l, t, r, b)
    }

    /** Where the screen keeps the outline it made for this stroke. */
    @Volatile var drawn: Any? = null

    fun copy(
        pen: Pen = this.pen,
        color: Int = this.color,
        width: Float = this.width,
        points: FloatArray = this.points,
        straight: Boolean = this.straight,
        closed: Boolean = this.closed,
        dash: Dash = this.dash,
        fill: Int? = this.fill,
    ) = Stroke(pen, color, width, points, straight, closed, dash, fill)

    override fun transformed(t: Similarity): Stroke {
        val s = t.scale
        val out = FloatArray(points.size)
        for (i in 0 until size) {
            out[3 * i] = t.x(x(i), y(i))
            out[3 * i + 1] = t.y(x(i), y(i))
            out[3 * i + 2] = w(i) * s
        }
        return copy(width = width * s, points = out)
    }

    override fun recolored(rgb: Int): Stroke = copy(color = rgb, fill = fill?.let { tint(rgb) })

    companion object {
        /** A light version of a colour, for the inside of shapes. */
        fun tint(rgb: Int): Int {
            fun ch(shift: Int) = 255 - ((255 - ((rgb shr shift) and 0xFF)) * 0.22f).toInt()
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }
}

/** Text and pictures: a rectangle that can be turned around its middle. */
sealed class PlacedItem : InkItem() {
    abstract val left: Float
    abstract val top: Float
    abstract val width: Float
    abstract val height: Float
    /** Radians, clockwise on the page. */
    abstract val angle: Float

    val centerX: Float get() = left + width / 2
    val centerY: Float get() = top + height / 2

    /** The corners as x, y pairs: top left, top right, bottom right, bottom left (before the turn). */
    fun corners(): FloatArray {
        val c = cos(angle)
        val s = sin(angle)
        val out = FloatArray(8)
        val hw = width / 2
        val hh = height / 2
        val dx = floatArrayOf(-hw, hw, hw, -hw)
        val dy = floatArrayOf(-hh, -hh, hh, hh)
        for (i in 0..3) {
            out[2 * i] = centerX + dx[i] * c - dy[i] * s
            out[2 * i + 1] = centerY + dx[i] * s + dy[i] * c
        }
        return out
    }

    /** Whether the point is on the item, [slack] around it included. */
    fun hit(x: Float, y: Float, slack: Float = 0f): Boolean {
        val c = cos(-angle)
        val s = sin(-angle)
        val dx = x - centerX
        val dy = y - centerY
        return abs(dx * c - dy * s) <= width / 2 + slack && abs(dx * s + dy * c) <= height / 2 + slack
    }

    override val bounds: InkBox by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val c = corners()
        InkBox(
            minOf(c[0], c[2], c[4], c[6]), minOf(c[1], c[3], c[5], c[7]),
            maxOf(c[0], c[2], c[4], c[6]), maxOf(c[1], c[3], c[5], c[7]),
        )
    }
}

/** Typed text. [height] is what the text took when it was last laid out. */
class TextItem(
    val text: String,
    override val left: Float,
    override val top: Float,
    override val width: Float,
    override val height: Float,
    val size: Float,
    val color: Int,
    override val angle: Float = 0f,
    val bold: Boolean = false,
) : PlacedItem() {

    /** Where the screen keeps the laid-out text. */
    @Volatile var drawn: Any? = null

    fun copy(
        text: String = this.text,
        left: Float = this.left,
        top: Float = this.top,
        width: Float = this.width,
        height: Float = this.height,
        size: Float = this.size,
        color: Int = this.color,
        angle: Float = this.angle,
        bold: Boolean = this.bold,
    ) = TextItem(text, left, top, width, height, size, color, angle, bold)

    override fun transformed(t: Similarity): TextItem {
        val s = t.scale
        val cx = t.x(centerX, centerY)
        val cy = t.y(centerX, centerY)
        return copy(
            left = cx - width * s / 2, top = cy - height * s / 2, width = width * s, height = height * s,
            size = size * s, angle = angle + t.angle,
        )
    }

    override fun recolored(rgb: Int): TextItem = copy(color = rgb)
}

/** A picture kept beside the page under the name [media]. */
class ImageItem(
    val media: String,
    override val left: Float,
    override val top: Float,
    override val width: Float,
    override val height: Float,
    override val angle: Float = 0f,
) : PlacedItem() {

    override fun transformed(t: Similarity): ImageItem {
        val s = t.scale
        val cx = t.x(centerX, centerY)
        val cy = t.y(centerX, centerY)
        return ImageItem(media, cx - width * s / 2, cy - height * s / 2, width * s, height * s, angle + t.angle)
    }

    override fun recolored(rgb: Int): ImageItem = this
}

/** A growing list of floats. */
class Floats(initial: Int = 96) {
    var data = FloatArray(initial)
        private set
    var size = 0
        private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun add(a: Float, b: Float) { add(a); add(b) }
    fun add(a: Float, b: Float, c: Float) { add(a); add(b); add(c) }
    fun clear() { size = 0 }
    fun toArray(): FloatArray = data.copyOf(size)
}
