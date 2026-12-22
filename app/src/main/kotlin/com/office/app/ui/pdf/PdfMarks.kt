package com.office.app.ui.pdf

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import java.util.Calendar
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** How see-through highlights and marker strokes are; they also multiply with the page, so text stays dark. */
const val MARKUP_OPACITY = 0.5f

/** The look of a freehand stroke. A marker is wide and see-through, like a highlighter pen. */
data class InkStyle(val rgb: Int, val widthPt: Float, val marker: Boolean = false) {
    val opacity: Float get() = if (marker) MARKUP_OPACITY else 1f
}

enum class ShapeKind { RECTANGLE, ELLIPSE, LINE, ARROW }

enum class MarkupKind(val subtype: String) {
    HIGHLIGHT(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT),
    UNDERLINE(PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE),
    STRIKEOUT(PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT),
    SQUIGGLY(PDAnnotationTextMarkup.SUB_TYPE_SQUIGGLY),
}

/** A rectangle on the displayed page, normalised like [PagePoint]. */
data class PageBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** The stamps on offer. [pdfName] is the stamp's /Name; the standard names are used where one fits. */
enum class StampKind(val pdfName: String, val rgb: Int, val symbol: Boolean = false) {
    APPROVED("Approved", 0x1E8449),
    REJECTED("NotApproved", 0xC0392B),
    DRAFT("Draft", 0x2F56B8),
    FINAL("Final", 0x1E8449),
    CONFIDENTIAL("Confidential", 0xC0392B),
    FOR_COMMENT("ForComment", 0x2F56B8),
    PAID("Paid", 0x1E8449),
    RECEIVED("Received", 0x2F56B8),
    URGENT("Urgent", 0xC0392B),
    CHECK("Check", 0x1E8449, symbol = true),
    CROSS("Cross", 0xC0392B, symbol = true),
    ;

    companion object {
        fun byName(name: String?): StampKind? = entries.firstOrNull { it.pdfName == name }
    }
}

/** A stamp to place: [label] is already in the reader's language (shown in capitals), [date] is optional. */
data class StampSpec(val kind: StampKind, val label: String, val date: String? = null) {
    /** What the annotation's /Contents holds, so other apps can list and read it. */
    val contents: String get() = listOfNotNull(label, date).joinToString("\n")

    companion object {
        /** Reads back a stamp this app wrote; null for stamps of other apps. */
        fun parse(name: String?, contents: String): StampSpec? {
            val kind = StampKind.byName(name) ?: return null
            val lines = contents.split('\n')
            return StampSpec(kind, lines.firstOrNull().orEmpty(), lines.getOrNull(1)?.takeIf { it.isNotBlank() })
        }
    }
}

/** The typefaces of stamps and text boxes. The app points [loader] at its bundled font; tests keep the system ones. */
object MarkFonts {
    @Volatile var loader: ((bold: Boolean) -> Typeface?)? = null
    val stamp: Typeface by lazy { runCatching { loader?.invoke(true) }.getOrNull() ?: Typeface.DEFAULT_BOLD }
    val text: Typeface by lazy { runCatching { loader?.invoke(false) }.getOrNull() ?: Typeface.SANS_SERIF }
}

/** Text is laid out at this size and scaled, so hinting at small sizes does not change the shapes. */
private const val REF_SIZE = 100f

internal fun markPaint(typeface: Typeface): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.typeface = typeface
    textSize = REF_SIZE
    isSubpixelText = true
}

/**
 * The outlines of one line of text as Android lays it out, so every script is shaped and ordered correctly.
 * Points are in text points, y growing down from the baseline at 0.
 */
internal class TextOutline(val contours: List<FloatArray>) {
    companion object {
        fun of(text: String, typeface: Typeface, sizePt: Float): TextOutline {
            if (text.isBlank()) return TextOutline(emptyList())
            val paint = markPaint(typeface)
            val path = Path()
            paint.getTextPath(text, 0, text.length, 0f, 0f, path)
            if (path.isEmpty) return TextOutline(emptyList())
            val k = sizePt / REF_SIZE
            // Triples of (fraction along the path, x, y); a repeated fraction starts a new contour.
            val raw = path.approximate(0.15f)
            val contours = ArrayList<FloatArray>()
            var current = FloatArrayList()
            var lastFraction = Float.NaN
            var i = 0
            while (i + 2 < raw.size) {
                val f = raw[i]
                if (current.size > 0 && f == lastFraction) {
                    if (current.size >= 6) contours += current.toArray()
                    current = FloatArrayList()
                }
                current.add(raw[i + 1] * k)
                current.add(raw[i + 2] * k)
                lastFraction = f
                i += 3
            }
            if (current.size >= 6) contours += current.toArray()
            return TextOutline(contours)
        }
    }
}

private class FloatArrayList {
    private var data = FloatArray(64)
    var size = 0
        private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun toArray(): FloatArray = data.copyOf(size)
}

/** Where the lines of a text box go, in points from its top-left corner. The file and the screen use the same. */
class TextBoxLayout(val text: String, val sizePt: Float, val boxed: Boolean, typeface: Typeface = MarkFonts.text) {
    val lines: List<String> = text.split('\n')
    val pad: Float = if (boxed) 5f else 2f
    val lineHeight: Float = sizePt * 1.25f
    val ascent: Float
    val descent: Float
    val width: Float
    val height: Float

    init {
        val paint = markPaint(typeface)
        val k = sizePt / REF_SIZE
        ascent = -paint.fontMetrics.ascent * k
        descent = paint.fontMetrics.descent * k
        val widest = lines.maxOfOrNull { paint.measureText(it) * k } ?: 0f
        width = max(widest, sizePt) + 2 * pad
        height = 2 * pad + ascent + descent + (lines.size - 1) * lineHeight
    }

    /** Baseline of line [i], from the top of the box. */
    fun baseline(i: Int): Float = pad + ascent + i * lineHeight
}

/** The parts of a stamp at its natural size, in points from its top-left corner (y down). */
class StampLayout(val spec: StampSpec, typeface: Typeface = MarkFonts.stamp) {
    val symbol: Boolean = spec.kind.symbol
    val labelSize = 18f
    val dateSize = 8f
    val border = 2.2f
    val radius = 5f
    val label: String = spec.label
    val date: String? = spec.date?.takeIf { !symbol }
    val labelX: Float
    val labelBaseline: Float
    val dateX: Float
    val dateBaseline: Float
    val width: Float
    val height: Float

    init {
        if (symbol) {
            labelX = 0f; labelBaseline = 0f; dateX = 0f; dateBaseline = 0f
            width = 24f
            height = 24f
        } else {
            val paint = markPaint(typeface)
            val k1 = labelSize / REF_SIZE
            val k2 = dateSize / REF_SIZE
            val lb = Rect().also { paint.getTextBounds(label, 0, label.length, it) }
            val db = date?.let { d -> Rect().also { paint.getTextBounds(d, 0, d.length, it) } }
            val labelW = lb.width() * k1
            val dateW = (db?.width() ?: 0) * k2
            val padX = 10f
            val padY = 6.5f
            val gap = 3.5f
            width = max(max(labelW, dateW) + 2 * padX, 40f)
            labelX = (width - labelW) / 2 - lb.left * k1
            labelBaseline = padY - lb.top * k1
            if (db != null) {
                val dateTop = labelBaseline + lb.bottom * k1 + gap
                dateX = (width - dateW) / 2 - db.left * k2
                dateBaseline = dateTop - db.top * k2
                height = dateBaseline + db.bottom * k2 + padY
            } else {
                dateX = 0f
                dateBaseline = 0f
                height = labelBaseline + lb.bottom * k1 + padY
            }
        }
    }

    /** The tick or cross of a symbol stamp as polylines in a 24-point box. */
    fun symbolStrokes(): List<FloatArray> = when (spec.kind) {
        StampKind.CHECK -> listOf(floatArrayOf(4.5f, 12.8f, 9.8f, 18.2f, 19.8f, 6.2f))
        else -> listOf(floatArrayOf(6.2f, 6.2f, 17.8f, 17.8f), floatArrayOf(17.8f, 6.2f, 6.2f, 17.8f))
    }

    val symbolWidth = 3.4f
}

/**
 * Writes annotations that other PDF apps show and can edit: ink drawings, shapes, text markup, text boxes and
 * stamps, each with its own appearance stream. All positions come in as [PagePoint]s on the displayed page.
 */
object PdfMarks {

    const val AUTHOR = "Inkwell"

    // --- common ---------------------------------------------------------------------------------------------

    private fun rotation(page: PDPage) = ((page.rotation % 360) + 360) % 360

    /** The page's size in points as displayed (its turn applied). */
    fun displaySize(page: PDPage): Pair<Float, Float> {
        val box = page.cropBox
        return if (rotation(page) == 90 || rotation(page) == 270) box.height to box.width else box.width to box.height
    }

    private fun user(page: PDPage, p: PagePoint) = PdfTools.toUserSpace(page, p)

    /** The rectangle in user space covering [box] on the displayed page. */
    private fun userRect(page: PDPage, box: PageBox): PDRectangle {
        val (x1, y1) = user(page, PagePoint(box.left, box.top))
        val (x2, y2) = user(page, PagePoint(box.right, box.bottom))
        return PDRectangle(min(x1, x2), min(y1, y2), abs(x2 - x1), abs(y2 - y1))
    }

    /** Turns an appearance drawn upright on the displayed page into the page's own coordinates. */
    private fun turn(degrees: Int): FloatArray? {
        if (degrees == 0) return null
        val r = Math.toRadians(degrees.toDouble())
        val c = cos(r).toFloat().let { if (abs(it) < 1e-6f) 0f else it }
        val s = sin(r).toFloat().let { if (abs(it) < 1e-6f) 0f else it }
        return floatArrayOf(c, s, -s, c, 0f, 0f)
    }

    internal fun appearance(doc: PDDocument, bbox: PDRectangle, matrix: FloatArray? = null, draw: (PDPageContentStream) -> Unit): PDAppearanceDictionary {
        val stream = PDAppearanceStream(doc)
        stream.bBox = bbox
        stream.resources = PDResources()
        if (matrix != null) stream.cosObject.setItem(COSName.MATRIX, COSArray().apply { matrix.forEach { add(COSFloat(it)) } })
        PDPageContentStream(doc, stream, stream.cosObject.createOutputStream(COSName.FLATE_DECODE)).use(draw)
        return PDAppearanceDictionary().apply { setNormalAppearance(stream) }
    }

    private fun PDPageContentStream.see(opacity: Float, multiply: Boolean) {
        if (opacity >= 1f && !multiply) return
        setGraphicsStateParameters(
            PDExtendedGraphicsState().apply {
                strokingAlphaConstant = opacity
                nonStrokingAlphaConstant = opacity
                if (multiply) blendMode = BlendMode.MULTIPLY
            },
        )
    }

    private fun PDPageContentStream.stroking(rgb: Int, width: Float) {
        val c = PdfTools.rgbFloats(rgb)
        setStrokingColor(c[0], c[1], c[2])
        setLineWidth(width)
        setLineCapStyle(1)
        setLineJoinStyle(1)
    }

    private fun PDPageContentStream.filling(rgb: Int) {
        val c = PdfTools.rgbFloats(rgb)
        setNonStrokingColor(c[0], c[1], c[2])
    }

    internal fun color(rgb: Int) = PDColor(PdfTools.rgbFloats(rgb), PDDeviceRGB.INSTANCE)

    internal fun prepare(ann: PDAnnotation, page: PDPage, rgb: Int?) {
        ann.annotationName = UUID.randomUUID().toString()
        ann.page = page
        ann.isPrinted = true
        if (rgb != null) ann.color = color(rgb)
        val now = Calendar.getInstance()
        ann.setModifiedDate(now)
        if (ann is PDAnnotationMarkup) {
            ann.titlePopup = AUTHOR
            ann.creationDate = now
        }
    }

    private fun bounds(points: List<FloatArray>, pad: Float): PDRectangle {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (a in points) {
            var i = 0
            while (i + 1 < a.size) {
                minX = min(minX, a[i]); maxX = max(maxX, a[i])
                minY = min(minY, a[i + 1]); maxY = max(maxY, a[i + 1])
                i += 2
            }
        }
        return PDRectangle(minX - pad, minY - pad, maxX - minX + 2 * pad, maxY - minY + 2 * pad)
    }

    /** A smooth line through the points: straight to the first midpoint, then curves from midpoint to midpoint. */
    private fun PDPageContentStream.smooth(p: FloatArray) {
        val n = p.size / 2
        if (n == 0) return
        moveTo(p[0], p[1])
        if (n == 1) { lineTo(p[0] + 0.01f, p[1]); return }
        if (n == 2) { lineTo(p[2], p[3]); return }
        var mx = (p[0] + p[2]) / 2
        var my = (p[1] + p[3]) / 2
        lineTo(mx, my)
        for (i in 1 until n - 1) {
            val cx = p[2 * i]
            val cy = p[2 * i + 1]
            val nx = (p[2 * i] + p[2 * i + 2]) / 2
            val ny = (p[2 * i + 1] + p[2 * i + 3]) / 2
            curveTo(mx + 2f / 3 * (cx - mx), my + 2f / 3 * (cy - my), nx + 2f / 3 * (cx - nx), ny + 2f / 3 * (cy - ny), nx, ny)
            mx = nx
            my = ny
        }
        lineTo(p[2 * n - 2], p[2 * n - 1])
    }

    private fun PDPageContentStream.outline(o: TextOutline, x: Float, baseline: Float, flipHeight: Float) {
        for (c in o.contours) {
            moveTo(x + c[0], flipHeight - (baseline + c[1]))
            var j = 2
            while (j + 1 < c.size) {
                lineTo(x + c[j], flipHeight - (baseline + c[j + 1]))
                j += 2
            }
            closePath()
        }
    }

    // --- ink ------------------------------------------------------------------------------------------------

    /** Adds a freehand drawing made of [strokes] as one ink annotation. */
    fun addInk(doc: PDDocument, pageIndex: Int, strokes: List<List<PagePoint>>, style: InkStyle): PDAnnotationMarkup {
        val page = doc.getPage(pageIndex)
        val paths = strokes.filter { it.isNotEmpty() }.map { s ->
            FloatArray(s.size * 2).also { a -> s.forEachIndexed { i, p -> val (x, y) = user(page, p); a[2 * i] = x; a[2 * i + 1] = y } }
        }
        require(paths.isNotEmpty()) { "Nothing drawn" }
        val ann = PDAnnotationMarkup()
        ann.cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
        prepare(ann, page, style.rgb)
        ann.inkList = paths.toTypedArray()
        ann.borderStyle = PDBorderStyleDictionary().apply { width = style.widthPt }
        if (style.marker) {
            ann.constantOpacity = style.opacity
            ann.subject = "Highlighter"
        }
        inkAppearance(doc, ann, paths, style.rgb, style.widthPt, style.opacity)
        PdfTools.addAnnotation(page, ann)
        return ann
    }

    /** Sets an ink annotation's rectangle and appearance from its strokes (in user space). */
    private fun inkAppearance(doc: PDDocument, ann: PDAnnotation, paths: List<FloatArray>, rgb: Int, width: Float, opacity: Float) {
        val rect = bounds(paths, width / 2 + 1f)
        ann.rectangle = rect
        ann.appearance = appearance(doc, rect) { cs ->
            cs.see(opacity, multiply = opacity < 1f)
            cs.stroking(rgb, width)
            paths.forEach { cs.smooth(it) }
            cs.stroke()
        }
    }

    // --- shapes ---------------------------------------------------------------------------------------------

    /** Adds a rectangle, ellipse, line or arrow from [a] to [b]. */
    fun addShape(doc: PDDocument, pageIndex: Int, kind: ShapeKind, a: PagePoint, b: PagePoint, rgb: Int, widthPt: Float): PDAnnotation {
        val page = doc.getPage(pageIndex)
        val (x1, y1) = user(page, a)
        val (x2, y2) = user(page, b)
        val ann: PDAnnotation = when (kind) {
            ShapeKind.RECTANGLE, ShapeKind.ELLIPSE -> {
                val sub = if (kind == ShapeKind.RECTANGLE) PDAnnotationSquareCircle.SUB_TYPE_SQUARE else PDAnnotationSquareCircle.SUB_TYPE_CIRCLE
                val half = widthPt / 2
                val rect = PDRectangle(min(x1, x2) - half, min(y1, y2) - half, abs(x2 - x1) + widthPt, abs(y2 - y1) + widthPt)
                PDAnnotationSquareCircle(sub).also { ann ->
                    prepare(ann, page, rgb)
                    ann.rectangle = rect
                    ann.borderStyle = PDBorderStyleDictionary().apply { width = widthPt }
                    ann.setRectDifferences(half)
                    ann.appearance = appearance(doc, rect) { cs ->
                        cs.stroking(rgb, widthPt)
                        val l = rect.lowerLeftX + half
                        val bt = rect.lowerLeftY + half
                        val w = rect.width - widthPt
                        val h = rect.height - widthPt
                        if (kind == ShapeKind.RECTANGLE) cs.addRect(l, bt, w, h) else cs.ellipse(l, bt, w, h)
                        cs.stroke()
                    }
                }
            }
            ShapeKind.LINE, ShapeKind.ARROW -> PDAnnotationLine().also { ann ->
                prepare(ann, page, rgb)
                ann.line = floatArrayOf(x1, y1, x2, y2)
                ann.borderStyle = PDBorderStyleDictionary().apply { width = widthPt }
                if (kind == ShapeKind.ARROW) ann.endPointEndingStyle = PDAnnotationLine.LE_OPEN_ARROW
                val head = if (kind == ShapeKind.ARROW) arrowHead(x1, y1, x2, y2, widthPt) else null
                val rect = bounds(listOfNotNull(floatArrayOf(x1, y1, x2, y2), head), widthPt + 1f)
                ann.rectangle = rect
                ann.appearance = appearance(doc, rect) { cs ->
                    cs.stroking(rgb, widthPt)
                    cs.moveTo(x1, y1)
                    cs.lineTo(x2, y2)
                    if (head != null) {
                        cs.moveTo(head[0], head[1])
                        cs.lineTo(x2, y2)
                        cs.lineTo(head[2], head[3])
                    }
                    cs.stroke()
                }
            }
        }
        PdfTools.addAnnotation(page, ann)
        return ann
    }

    /** The two ends of an open arrow head at ([x2], [y2]) for a line from ([x1], [y1]). */
    fun arrowHead(x1: Float, y1: Float, x2: Float, y2: Float, widthPt: Float): FloatArray {
        val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
        val len = max(7f, widthPt * 4.5f)
        val spread = Math.toRadians(27.0)
        return floatArrayOf(
            x2 - len * cos(angle - spread).toFloat(), y2 - len * sin(angle - spread).toFloat(),
            x2 - len * cos(angle + spread).toFloat(), y2 - len * sin(angle + spread).toFloat(),
        )
    }

    private fun PDPageContentStream.ellipse(x: Float, y: Float, w: Float, h: Float) {
        val k = 0.5522848f
        val rx = w / 2
        val ry = h / 2
        val cx = x + rx
        val cy = y + ry
        moveTo(cx + rx, cy)
        curveTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
        curveTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
        curveTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
        curveTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
        closePath()
    }

    // --- text markup ----------------------------------------------------------------------------------------

    /** Highlights, underlines, strikes out or squiggles the text in [boxes] (one per line of text). */
    fun addMarkup(doc: PDDocument, pageIndex: Int, kind: MarkupKind, boxes: List<PageBox>, rgb: Int, text: String): PDAnnotationTextMarkup {
        require(boxes.isNotEmpty()) { "Nothing marked" }
        val page = doc.getPage(pageIndex)
        // Corners in the order other apps expect: upper left, upper right, lower left, lower right (as displayed).
        val quads = boxes.map { b ->
            listOf(PagePoint(b.left, b.top), PagePoint(b.right, b.top), PagePoint(b.left, b.bottom), PagePoint(b.right, b.bottom))
                .flatMap { user(page, it).toList() }.toFloatArray()
        }
        val ann = PDAnnotationTextMarkup(kind.subtype)
        prepare(ann, page, rgb)
        ann.quadPoints = quads.reduce { acc, q -> acc + q }
        if (text.isNotBlank()) ann.contents = text
        if (kind == MarkupKind.HIGHLIGHT) ann.constantOpacity = MARKUP_OPACITY
        val rect = bounds(quads, 1f)
        ann.rectangle = rect
        ann.appearance = appearance(doc, rect) { cs ->
            if (kind == MarkupKind.HIGHLIGHT) {
                cs.see(MARKUP_OPACITY, multiply = true)
                cs.filling(rgb)
                for (q in quads) {
                    cs.moveTo(q[0], q[1]); cs.lineTo(q[2], q[3]); cs.lineTo(q[6], q[7]); cs.lineTo(q[4], q[5]); cs.closePath()
                }
                cs.fill()
            } else {
                for (q in quads) markupLine(cs, kind, q, rgb)
            }
        }
        PdfTools.addAnnotation(page, ann)
        return ann
    }

    /** The line of an underline, strike-out or squiggle along one quad. */
    private fun markupLine(cs: PDPageContentStream, kind: MarkupKind, q: FloatArray, rgb: Int) {
        // From lower left to upper left is "up" for the text, whatever the page's turn.
        val ux = q[0] - q[4]
        val uy = q[1] - q[5]
        val height = kotlin.math.hypot(ux, uy).coerceAtLeast(1f)
        val width = (height / 14f).coerceAtLeast(0.6f)
        cs.stroking(rgb, width)
        val t = when (kind) { MarkupKind.STRIKEOUT -> 0.46f; else -> 0.12f }
        val sx = q[4] + ux * t
        val sy = q[5] + uy * t
        val ex = q[6] + ux * t
        val ey = q[7] + uy * t
        if (kind != MarkupKind.SQUIGGLY) {
            cs.moveTo(sx, sy)
            cs.lineTo(ex, ey)
        } else {
            val len = kotlin.math.hypot(ex - sx, ey - sy)
            val step = (height / 5f).coerceAtLeast(1.5f)
            val n = (len / step).toInt().coerceAtLeast(2)
            val ax = ux * 0.06f
            val ay = uy * 0.06f
            for (i in 0..n) {
                val f = i / n.toFloat()
                val up = if (i % 2 == 0) 1f else -1f
                val x = sx + (ex - sx) * f + ax * up
                val y = sy + (ey - sy) * f + ay * up
                if (i == 0) cs.moveTo(x, y) else cs.lineTo(x, y)
            }
        }
        cs.stroke()
    }

    // --- text boxes -----------------------------------------------------------------------------------------

    /** Light background for a boxed text box: the text colour mixed into white. */
    fun boxFill(rgb: Int): Int {
        fun ch(shift: Int) = (255 - (255 - ((rgb shr shift) and 0xFF)) * 0.1f).toInt().coerceIn(0, 255)
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Adds a text box with its top-left corner at [at]; [boxed] gives it a border and a light background. */
    fun addTextBox(doc: PDDocument, pageIndex: Int, at: PagePoint, text: String, sizePt: Float, rgb: Int, boxed: Boolean): PDAnnotationMarkup {
        val page = doc.getPage(pageIndex)
        val layout = TextBoxLayout(text, sizePt, boxed)
        val (dw, dh) = displaySize(page)
        val rect = userRect(page, textBoxPlace(at, layout, dw, dh))
        val ann = PDAnnotationMarkup()
        ann.cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_FREETEXT)
        prepare(ann, page, if (boxed) boxFill(rgb) else null)
        val c = PdfTools.rgbFloats(rgb)
        ann.defaultAppearance = "/Helv ${fmt(sizePt)} Tf ${fmt(c[0])} ${fmt(c[1])} ${fmt(c[2])} rg"
        ann.contents = text
        ann.borderStyle = PDBorderStyleDictionary().apply { width = if (boxed) 1f else 0f }
        ann.rectangle = rect
        ann.appearance = appearance(doc, PDRectangle(0f, 0f, layout.width, layout.height), turn(rotation(page))) { cs ->
            if (boxed) {
                cs.filling(boxFill(rgb))
                cs.addRect(0.5f, 0.5f, layout.width - 1f, layout.height - 1f)
                cs.fill()
                cs.stroking(rgb, 1f)
                cs.addRect(0.5f, 0.5f, layout.width - 1f, layout.height - 1f)
                cs.stroke()
            }
            cs.filling(rgb)
            var any = false
            layout.lines.forEachIndexed { i, line ->
                val o = TextOutline.of(line, MarkFonts.text, sizePt)
                if (o.contours.isNotEmpty()) {
                    cs.outline(o, layout.pad, layout.baseline(i), layout.height)
                    any = true
                }
            }
            if (any) cs.fill()
        }
        PdfTools.addAnnotation(page, ann)
        return ann
    }

    /** Where a text box with its top-left corner at [at] goes on a page [pageW] by [pageH] points: kept on the page when it fits. */
    fun textBoxPlace(at: PagePoint, layout: TextBoxLayout, pageW: Float, pageH: Float): PageBox {
        val w = layout.width / pageW
        val h = layout.height / pageH
        val left = if (at.x + w > 1f) max(0f, 1f - w) else at.x
        val top = if (at.y + h > 1f) max(0f, 1f - h) else at.y
        return PageBox(left, top, left + w, top + h)
    }

    /** Where a stamp centred on [center], [widthFraction] of the page wide, goes on a page [pageW] by [pageH] points. */
    fun stampPlace(center: PagePoint, widthFraction: Float, layout: StampLayout, pageW: Float, pageH: Float): PageBox {
        val w = widthFraction
        val h = widthFraction * pageW * layout.height / layout.width / pageH
        return PageBox(center.x - w / 2, center.y - h / 2, center.x + w / 2, center.y + h / 2)
    }

    private fun fmt(v: Float): String = "%.3f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')

    // --- stamps ---------------------------------------------------------------------------------------------

    /** Adds [spec] centred on [center], [widthFraction] of the page's width wide. */
    fun addStamp(doc: PDDocument, pageIndex: Int, center: PagePoint, widthFraction: Float, spec: StampSpec): PDAnnotationRubberStamp {
        val page = doc.getPage(pageIndex)
        val layout = StampLayout(spec)
        val (dw, dh) = displaySize(page)
        val rect = userRect(page, stampPlace(center, widthFraction, layout, dw, dh))
        val ann = PDAnnotationRubberStamp()
        prepare(ann, page, spec.kind.rgb)
        ann.name = spec.kind.pdfName
        ann.contents = spec.contents
        ann.rectangle = rect
        ann.appearance = appearance(doc, PDRectangle(0f, 0f, layout.width, layout.height), turn(rotation(page))) { cs ->
            val rgb = spec.kind.rgb
            val hgt = layout.height
            if (layout.symbol) {
                cs.stroking(rgb, layout.symbolWidth)
                for (s in layout.symbolStrokes()) {
                    cs.moveTo(s[0], hgt - s[1])
                    var j = 2
                    while (j + 1 < s.size) { cs.lineTo(s[j], hgt - s[j + 1]); j += 2 }
                }
                cs.stroke()
            } else {
                cs.stroking(rgb, layout.border)
                val inset = layout.border / 2
                cs.roundRect(inset, inset, layout.width - layout.border, hgt - layout.border, layout.radius)
                cs.stroke()
                cs.filling(rgb)
                val label = TextOutline.of(layout.label, MarkFonts.stamp, layout.labelSize)
                cs.outline(label, layout.labelX, layout.labelBaseline, hgt)
                layout.date?.let { d -> cs.outline(TextOutline.of(d, MarkFonts.stamp, layout.dateSize), layout.dateX, layout.dateBaseline, hgt) }
                if (label.contours.isNotEmpty() || layout.date != null) cs.fill()
            }
        }
        PdfTools.addAnnotation(page, ann)
        return ann
    }

    private fun PDPageContentStream.roundRect(x: Float, y: Float, w: Float, h: Float, r0: Float) {
        val r = min(r0, min(w, h) / 2)
        val k = 0.5522848f * r
        moveTo(x + r, y)
        lineTo(x + w - r, y)
        curveTo(x + w - r + k, y, x + w, y + r - k, x + w, y + r)
        lineTo(x + w, y + h - r)
        curveTo(x + w, y + h - r + k, x + w - r + k, y + h, x + w - r, y + h)
        lineTo(x + r, y + h)
        curveTo(x + r - k, y + h, x, y + h - r + k, x, y + h - r)
        lineTo(x, y + r)
        curveTo(x, y + r - k, x + r - k, y, x + r, y)
        closePath()
    }

    // --- erasing --------------------------------------------------------------------------------------------

    /**
     * Removes what [cuts] point at. An ink drawing loses only the strokes listed, or goes when none is left.
     * Annotations are found by their unique name when they have one, and strokes by where they start, so cuts made
     * on an older list of annotations still remove the right things, or nothing.
     */
    fun erase(doc: PDDocument, cuts: List<EraseCut>): Int {
        var changed = 0
        for ((pageIndex, pageCuts) in cuts.groupBy { it.page }) {
            if (pageIndex !in 0 until doc.numberOfPages) continue
            val page = doc.getPage(pageIndex)
            val list = page.annotations.toMutableList()
            val drop = HashSet<Int>()
            for (cut in pageCuts) {
                val at = if (cut.id != null) {
                    list.indexOfFirst { it.annotationName == cut.id && it.subtype == cut.subtype }
                } else {
                    cut.index.takeIf { list.getOrNull(it)?.let { a -> a.subtype == cut.subtype && a.annotationName == null } == true } ?: -1
                }
                if (at < 0) continue
                val ann = list[at]
                val markup = (ann as? PDAnnotationMarkup)?.takeIf { ann.subtype == PDAnnotationMarkup.SUB_TYPE_INK }
                val ink = markup?.inkList
                val keys = cut.strokes
                if (keys == null || markup == null || ink == null) {
                    drop += at
                } else {
                    val stays = BooleanArray(ink.size) { i -> ink[i].let { a -> keys.none { k -> a.size >= 2 && k.matches(a.size / 2, PdfTools.fromUser(page, a[0], a[1])) } } }
                    val kept = ink.filterIndexed { i, _ -> stays[i] }
                    if (kept.size == ink.size) continue
                    if (kept.isEmpty()) {
                        drop += at
                    } else if (!PdfInk.keepOnly(doc, markup, ink.toList()) { stays[it] }) {
                        markup.inkList = kept.toTypedArray()
                        val c = markup.color?.components
                        val rgb = if (c != null && c.size >= 3) rgbOf(c[0], c[1], c[2]) else 0
                        val width = markup.borderStyle?.width ?: 1f
                        inkAppearance(doc, markup, kept, rgb, width, markup.constantOpacity)
                        markup.setModifiedDate(Calendar.getInstance())
                    }
                }
                changed++
            }
            if (drop.isNotEmpty()) {
                val popups = drop.mapNotNull { (list[it] as? PDAnnotationMarkup)?.popup?.cosObject }.toSet()
                page.annotations = list.filterIndexed { i, a -> i !in drop && a.cosObject !in popups }
            }
        }
        return changed
    }

    // --- pages ----------------------------------------------------------------------------------------------

    /** Puts the pages in [order] (old indexes, each once). Links, bookmarks and annotations keep working. */
    fun reorder(doc: PDDocument, order: List<Int>) {
        val pages = doc.pages.toList()
        require(order.size == pages.size && order.toSet() == pages.indices.toSet()) { "Not a page order" }
        if (order == pages.indices.toList()) return
        // Pages can take their size, turn and resources from the branch of the page tree they sit in; write
        // them on each page before it moves to another branch.
        for (p in pages) {
            p.resources = p.resources
            p.mediaBox = p.mediaBox
            p.cropBox = p.cropBox
            p.rotation = p.rotation
        }
        val root = doc.documentCatalog.cosObject.getCOSDictionary(COSName.PAGES)
        val kids = COSArray()
        for (i in order) {
            val d = pages[i].cosObject
            d.setItem(COSName.PARENT, root)
            kids.add(d)
        }
        root.setItem(COSName.KIDS, kids)
        root.setInt(COSName.COUNT, kids.size())
    }

    /** Turns the pages in [indexes] by [degrees] (a multiple of 90). */
    fun rotate(doc: PDDocument, indexes: Collection<Int>, degrees: Int) {
        for (i in indexes) {
            if (i !in 0 until doc.numberOfPages) continue
            val p = doc.getPage(i)
            p.rotation = ((p.rotation + degrees) % 360 + 360) % 360
        }
    }

    /** Removes the pages in [indexes]; at least one page always stays. */
    fun delete(doc: PDDocument, indexes: Collection<Int>) {
        val drop = indexes.filter { it in 0 until doc.numberOfPages }.toSet()
        require(drop.size < doc.numberOfPages) { "A PDF needs at least one page" }
        val pages = doc.pages.toList()
        for (i in drop.sortedDescending()) doc.removePage(pages[i])
    }
}

/** A part of an annotation to erase: all of it, or only the listed [strokes] of an ink drawing. */
data class EraseCut(val page: Int, val index: Int, val subtype: String, val id: String?, val strokes: Set<StrokeKey>? = null)
