package com.office.app.ui.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import java.io.OutputStream

/** Draws slides, the same way for the screen, for small pictures of them, for presenting and for PDF files. */
object SlideRenderer {

    private const val EMU_PER_POINT = 12700f

    /** Pictures in a PDF file have about 200 dots to the inch. */
    private const val PAPER = 200f / 72f

    /** Draws [slide] scaled so that one EMU is [scale] canvas units; [sharp] is how many dots a unit has. */
    fun draw(canvas: Canvas, slide: Slide, pres: Presentation, scale: Float, pictures: SlidePictures = SlidePictures(), sharp: Float = 1f) {
        val point = EMU_PER_POINT * scale
        canvas.save()
        canvas.scale(point, point)
        SlidePainter(pictures, point * sharp).draw(canvas, slide, pres.width / EMU_PER_POINT, pres.height / EMU_PER_POINT)
        canvas.restore()
    }

    /** Writes every slide as one PDF page sized like the slide. */
    fun exportPdf(pres: Presentation, out: OutputStream) {
        val pdf = PdfDocument()
        val w = (pres.width / EMU_PER_POINT).toInt().coerceAtLeast(1)
        val h = (pres.height / EMU_PER_POINT).toInt().coerceAtLeast(1)
        val pictures = SlidePictures()
        pres.slides.forEachIndexed { i, slide ->
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
            draw(page.canvas, slide, pres, 1f / EMU_PER_POINT, pictures, PAPER)
            pdf.finishPage(page)
        }
        pdf.writeTo(out)
        pdf.close()
    }

    /** One slide as a bitmap [widthPx] wide. */
    fun thumbnail(pres: Presentation, slide: Slide, widthPx: Int, pictures: SlidePictures = SlidePictures()): Bitmap {
        val scale = widthPx.toFloat() / pres.width
        val bmp = Bitmap.createBitmap(widthPx, (pres.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp), slide, pres, scale, pictures)
        return bmp
    }
}
