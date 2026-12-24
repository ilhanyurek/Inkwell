package com.office.app.export

import android.graphics.Canvas
import com.office.app.ui.slides.SlidePainter
import com.office.app.ui.slides.SlidePictures
import com.office.core.docx.LayoutItem
import com.office.core.docx.PageField
import com.office.core.pptx.SlideShape
import com.office.core.text.ParaLook

/** Draws the text of Word documents and the shapes that belong to it. */
internal open class DocumentPainter(spaceBetween: (ParaLook, ParaLook) -> Float) : Typesetter(spaceBetween) {
    override val dots: Float get() = 200f / 72f

    private val painter by lazy { SlidePainter(SlidePictures(), dots) }

    override fun shapes(c: Canvas, shapes: List<SlideShape>, numbers: (PageField) -> String, ink: Int) =
        painter.shapes(c, shapes, ink) { items: List<LayoutItem>, width, color -> Stack(items, width, numbers, color) }
}
