package com.office.app.ui.pdf

import kotlin.math.max
import kotlin.math.min

/**
 * Marks as the viewer will read them back from the file, made at once from what the user did. They are drawn
 * while the file is written, so a new mark never blinks. Page sizes are in points as displayed.
 */
internal object MarkGhosts {

    fun shape(page: Int, kind: ShapeKind, a: PagePoint, b: PagePoint, rgb: Int, widthPt: Float, pageW: Float, pageH: Float): AnnotationInfo {
        val hx = widthPt / 2 / pageW
        val hy = widthPt / 2 / pageH
        val l = min(a.x, b.x)
        val t = min(a.y, b.y)
        val r = max(a.x, b.x)
        val bt = max(a.y, b.y)
        return when (kind) {
            ShapeKind.RECTANGLE, ShapeKind.ELLIPSE -> AnnotationInfo(
                page, -1, if (kind == ShapeKind.RECTANGLE) "Square" else "Circle", "",
                l - hx, t - hy, r + hx, bt + hy, color = rgb, widthPt = widthPt,
            )
            ShapeKind.LINE, ShapeKind.ARROW -> AnnotationInfo(
                page, -1, "Line", "", l - hx, t - hy, r + hx, bt + hy, color = rgb, widthPt = widthPt,
                line = listOf(a, b), lineEnd = if (kind == ShapeKind.ARROW) "OpenArrow" else null,
            )
        }
    }

    fun markup(page: Int, kind: MarkupKind, boxes: List<PageBox>, rgb: Int, text: String): AnnotationInfo = AnnotationInfo(
        page, -1, kind.subtype, text,
        boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom },
        color = rgb,
        opacity = if (kind == MarkupKind.HIGHLIGHT) MARKUP_OPACITY else 1f,
        quads = boxes.map { b -> listOf(PagePoint(b.left, b.top), PagePoint(b.right, b.top), PagePoint(b.left, b.bottom), PagePoint(b.right, b.bottom)) },
    )

    fun textBox(page: Int, at: PagePoint, text: String, sizePt: Float, rgb: Int, boxed: Boolean, pageW: Float, pageH: Float): AnnotationInfo {
        val box = PdfMarks.textBoxPlace(at, TextBoxLayout(text, sizePt, boxed), pageW, pageH)
        return AnnotationInfo(
            page, -1, "FreeText", text, box.left, box.top, box.right, box.bottom,
            color = rgb, fontSizePt = sizePt, widthPt = if (boxed) 1f else 0f, fill = if (boxed) PdfMarks.boxFill(rgb) else null,
        )
    }

    fun stamp(page: Int, center: PagePoint, widthFraction: Float, spec: StampSpec, pageW: Float, pageH: Float): AnnotationInfo {
        val box = PdfMarks.stampPlace(center, widthFraction, StampLayout(spec), pageW, pageH)
        return AnnotationInfo(page, -1, "Stamp", spec.contents, box.left, box.top, box.right, box.bottom, color = spec.kind.rgb, name = spec.kind.pdfName)
    }
}
