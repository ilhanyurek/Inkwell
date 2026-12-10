package com.office.app.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.office.core.scan.DocumentDetector
import com.office.core.scan.ImageFilters
import com.office.core.scan.Quad
import com.office.core.scan.ScanFilter
import java.io.File

/** Bitmap work of the scanner: finding the page, straightening it, turning it and cleaning it up. */
object ScanImages {

    /** Long side of the stored photos and of the pages written to the PDF (about 220 dpi for A4). */
    const val MAX_SIDE = 2600

    /** Finds the page in [source]; null when no clear page edge is seen or the page fills almost all of it. */
    fun detect(source: Bitmap): Quad? {
        val s = minOf(1f, 640f / maxOf(source.width, source.height))
        val small = if (s < 1f) {
            Bitmap.createScaledBitmap(source, (source.width * s).toInt().coerceAtLeast(1), (source.height * s).toInt().coerceAtLeast(1), true)
        } else source
        try {
            val px = IntArray(small.width * small.height)
            small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
            val q = DocumentDetector.detect(px, small.width, small.height) ?: return null
            if (q.area > 0.92f * small.width * small.height) return null
            return q.scaled(source.width.toFloat() / small.width, source.height.toFloat() / small.height)
        } finally {
            if (small !== source) small.recycle()
        }
    }

    /** Decodes a stored page photo no larger than about [maxSide] (powers of two only, so it stays sharp). */
    fun decode(file: File, maxSide: Int = MAX_SIDE): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * The page inside [quad] (in pixels of a photo [photoWidth] wide) cut out of [source] and straightened,
     * at most [maxSide] pixels on its long side. [source] may be a smaller copy of the photo.
     */
    fun straighten(source: Bitmap, photoWidth: Int, quad: Quad, maxSide: Int): Bitmap {
        val k = source.width.toFloat() / photoWidth
        val q = quad.scaled(k)
        val (w0, h0) = quad.outputSize()
        // Never larger than the source holds detail for.
        val s = minOf(1f, maxSide.toFloat() / maxOf(w0, h0), k)
        val w = (w0 * s).toInt().coerceAtLeast(1)
        val h = (h0 * s).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val src = floatArrayOf(
            q.topLeft.x, q.topLeft.y, q.topRight.x, q.topRight.y,
            q.bottomRight.x, q.bottomRight.y, q.bottomLeft.x, q.bottomLeft.y,
        )
        val dst = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
        val m = Matrix()
        m.setPolyToPoly(src, 0, dst, 0, 4)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(source, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        return out
    }

    /** [bmp] turned clockwise by [degrees] (a multiple of 90); recycles [bmp] when a new bitmap is made. */
    fun rotate(bmp: Bitmap, degrees: Int): Bitmap {
        val d = ((degrees % 360) + 360) % 360
        if (d == 0) return bmp
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(d.toFloat()) }, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    /** [bmp] with [filter] applied; recycles [bmp] when a new bitmap is made. */
    fun filter(bmp: Bitmap, filter: ScanFilter): Bitmap {
        if (filter == ScanFilter.ORIGINAL) return bmp
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return Bitmap.createBitmap(ImageFilters.apply(filter, px, w, h), w, h, Bitmap.Config.ARGB_8888)
    }

    /** The finished page: straightened, turned and filtered. */
    fun render(source: Bitmap, photoWidth: Int, quad: Quad, rotation: Int, filter: ScanFilter, maxSide: Int): Bitmap =
        filter(rotate(straighten(source, photoWidth, quad, maxSide), rotation), filter)
}
