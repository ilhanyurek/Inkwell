package com.office.app.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import com.office.core.docx.PictureView
import com.office.core.image.PictureKind
import com.office.core.image.Tiff
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Decodes pictures from documents: whatever Android can read, plus TIFF and the metafiles of Windows, which it cannot. */
object Pictures {

    /** [bytes] as a bitmap at most about [maxPx] wide (and high), or null when it is not a picture we can read. */
    fun decode(bytes: ByteArray, maxPx: Int = 1600): Bitmap? = runCatching {
        val limit = maxPx.coerceAtLeast(64)
        if (Metafile.isOne(bytes)) return Metafile.draw(bytes, limit)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= limit || bounds.outHeight / (sample * 2) >= limit) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: damaged(bytes, sample)
        } else {
            tiff(bytes, limit)
        }
    }.getOrNull()

    /** [bytes] of a photo, upright and at most [maxSide] wide and high. */
    fun photo(bytes: ByteArray, maxSide: Int): Bitmap? {
        val raw = decode(bytes, maxSide) ?: return null
        val m = turn(bytes) ?: Matrix()
        val s = maxSide.toFloat() / maxOf(raw.width, raw.height)
        if (s < 1f) m.postScale(s, s)
        if (m.isIdentity) return raw
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
    }

    /** How a photo is turned and mirrored to be upright, or null when it is. Cameras only write that down beside the picture. */
    fun turn(bytes: ByteArray): Matrix? {
        val m = Matrix()
        when (runCatching { ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrNull()) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
            else -> return null
        }
        return m
    }

    /** The part of the picture that a document shows, the way up it shows it. */
    fun decode(bytes: ByteArray, maxPx: Int, view: PictureView): Bitmap? {
        val whole = decode(bytes, if (view.cropped) (maxPx / (1f - maxOf(view.left + view.right, view.top + view.bottom))).toInt().coerceAtMost(4000) else maxPx) ?: return null
        // Other angles are left to the one who draws it.
        val turned = if (view.turned % 90f == 0f) view.turned else 0f
        if (!view.cropped && turned == 0f) return whole
        return runCatching {
            val x = (whole.width * view.left).toInt()
            val y = (whole.height * view.top).toInt()
            val w = (whole.width * (1f - view.left - view.right)).toInt().coerceIn(1, whole.width - x)
            val h = (whole.height * (1f - view.top - view.bottom)).toInt().coerceIn(1, whole.height - y)
            Bitmap.createBitmap(whole, x, y, w, h, Matrix().apply { if (turned != 0f) postRotate(turned) }, true)
        }.getOrDefault(whole)
    }

    /** True when [bytes] is a picture only our own decoder can read. */
    fun needsConversion(bytes: ByteArray): Boolean = Tiff.isTiff(bytes) || Metafile.isOne(bytes)

    /** [bytes] as a PNG when they are a picture that Office cannot show, such as the drawings of LibreOffice; null for all that it can. */
    fun forOffice(bytes: ByteArray): ByteArray? {
        if (PictureKind.of(bytes).common) return null
        // Drawings have no dots of their own, so they get as many as a printer needs.
        val side = Metafile.size(bytes)?.let { (w, h) -> (maxOf(w, h) / 72f * 220f).toInt().coerceIn(200, 2400) } ?: 4000
        val picture = decode(bytes, side) ?: return null
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { picture.recycle() }
    }

    /** As much of a damaged picture as can still be read. */
    private fun damaged(bytes: ByteArray, sample: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < 28) return null
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sample)
            decoder.setOnPartialImageListener { true }
        }
    }

    private fun tiff(bytes: ByteArray, limit: Int): Bitmap? {
        val img = Tiff.decode(bytes) ?: return null
        val full = Bitmap.createBitmap(img.argb, img.width, img.height, Bitmap.Config.ARGB_8888)
        val scale = minOf(1f, limit * 2f / maxOf(img.width, img.height))
        if (scale >= 1f) return full
        return Bitmap.createScaledBitmap(full, (img.width * scale).toInt().coerceAtLeast(1), (img.height * scale).toInt().coerceAtLeast(1), true)
            .also { if (it !== full) full.recycle() }
    }
}
