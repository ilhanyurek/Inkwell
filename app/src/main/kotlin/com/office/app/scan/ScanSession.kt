package com.office.app.scan

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.office.app.tools.PdfOps
import com.office.core.scan.Pt
import com.office.core.scan.Quad
import com.office.core.scan.ScanFilter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One page of a scan: the photo (upright, at most [ScanImages.MAX_SIDE] pixels), where the page is in it,
 * how it is turned and which filter it gets. [found] is false when the page edges had to be guessed.
 */
data class ScanPage(
    val id: Long,
    val file: File,
    val width: Int,
    val height: Int,
    val quad: Quad,
    val rotation: Int = 0,
    val filter: ScanFilter = ScanFilter.AUTO,
    val found: Boolean = true,
)

/**
 * The pages of the scan being made. Photos and a small index live in [dir], so a scan survives the app being
 * closed while the camera is open, and an unsaved scan is still there the next time the scanner opens.
 */
class ScanSession(private val context: Context, val dir: File) {

    val pages = mutableStateListOf<ScanPage>()

    /** The page whose corners are being adjusted, if any. */
    var editing by mutableStateOf<Long?>(null)

    /** The page shown in the review. */
    var current by mutableIntStateOf(0)

    private var lastId = 0L
    private val index get() = File(dir, "session.json")

    private val previews = object : LruCache<String, Bitmap>(40 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val sources = object : LruCache<Long, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    init {
        restore()
    }

    fun page(id: Long?): ScanPage? = pages.firstOrNull { it.id == id }

    private fun nextId(): Long {
        lastId = maxOf(lastId + 1, System.currentTimeMillis())
        return lastId
    }

    /** Adds the image at [uri]; [detect] looks for the page edges. Null when the image cannot be read. */
    suspend fun add(uri: Uri, detect: Boolean, filter: ScanFilter, at: Int = -1): ScanPage? {
        val page = withContext(Dispatchers.IO) {
            val bmp = runCatching { PdfOps.decodeImage(context, uri, ScanImages.MAX_SIDE) }.getOrNull() ?: return@withContext null
            try { store(bmp, detect, filter) } finally { bmp.recycle() }
        } ?: return null
        insert(page, at)
        return page
    }

    /** Adds a picture that is already in memory (used for previews and tests). */
    suspend fun add(bmp: Bitmap, detect: Boolean, filter: ScanFilter): ScanPage {
        val page = withContext(Dispatchers.IO) { store(bmp, detect, filter) }
        insert(page, -1)
        return page
    }

    private fun store(bmp: Bitmap, detect: Boolean, filter: ScanFilter): ScanPage {
        dir.mkdirs()
        val id = nextId()
        val file = File(dir, "page-$id.jpg")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        val quad = if (detect) ScanImages.detect(bmp) else null
        return ScanPage(id, file, bmp.width, bmp.height, quad ?: Quad.full(bmp.width, bmp.height), 0, filter, found = quad != null || !detect)
    }

    private fun insert(page: ScanPage, at: Int) {
        val i = if (at in 0..pages.size) at else pages.size
        pages.add(i, page)
        current = i
        persist()
    }

    fun update(page: ScanPage) {
        val i = pages.indexOfFirst { it.id == page.id }
        if (i < 0) return
        pages[i] = page
        persist()
    }

    fun remove(id: Long) {
        val i = pages.indexOfFirst { it.id == id }
        if (i < 0) return
        val page = pages.removeAt(i)
        page.file.delete()
        sources.remove(id shl 1)
        sources.remove((id shl 1) or 1L)
        if (editing == id) editing = null
        current = current.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        persist()
    }

    /** Ends the scan: forgets the pages and deletes their photos. */
    fun clear() {
        pages.clear()
        editing = null
        current = 0
        previews.evictAll()
        sources.evictAll()
        dir.deleteRecursively()
    }

    /**
     * The photo of [page] for showing it: a small copy for thumbnails (shrunk while decoding, so it stays
     * sharp), else one of at least 1600 pixels.
     */
    suspend fun source(page: ScanPage, maxSide: Int = 1600): Bitmap? = withContext(Dispatchers.IO) {
        val small = maxSide <= 800
        val key = (page.id shl 1) or (if (small) 1L else 0L)
        sources.get(key) ?: ScanImages.decode(page.file, if (small) maxSide else 1600)?.also { sources.put(key, it) }
    }

    /** The finished look of [page] at most [maxSide] pixels on its long side. */
    suspend fun preview(page: ScanPage, maxSide: Int): Bitmap? {
        val key = "${page.id}|${page.quad}|${page.rotation}|${page.filter}|$maxSide"
        previews.get(key)?.let { return it }
        val src = source(page, maxSide) ?: return null
        return withContext(Dispatchers.Default) {
            ScanImages.render(src, page.width, page.quad, page.rotation, page.filter, maxSide).also { previews.put(key, it) }
        }
    }

    /**
     * Writes all pages to [output] as a PDF. With [recognizer] the text of each page goes in as a hidden layer;
     * when recognition cannot run, the PDF is still written and the reason is returned.
     */
    suspend fun writePdf(output: File, recognizer: TextRecognizer?, onProgress: (page: Int, of: Int) -> Unit): OcrUnavailableException? =
        withContext(Dispatchers.IO) {
            val all = pages.toList()
            var problem: OcrUnavailableException? = null
            PDDocument().use { doc ->
                var font: PDFont? = null
                for ((i, page) in all.withIndex()) {
                    onProgress(i + 1, all.size)
                    val src = ScanImages.decode(page.file) ?: continue
                    val img = ScanImages.render(src, page.width, page.quad, page.rotation, page.filter, ScanImages.MAX_SIDE)
                    src.recycle()
                    val ocr = if (recognizer != null && problem == null) {
                        try {
                            recognizer.recognize(img)
                        } catch (e: OcrUnavailableException) {
                            problem = e; null
                        } catch (e: Exception) {
                            problem = OcrUnavailableException(OcrUnavailableException.Reason.ENGINE, e); null
                        }
                    } else null
                    val f = if (ocr != null && !ocr.isEmpty) font ?: OcrPdf.font(doc).also { font = it } else null
                    OcrPdf.addScannedPage(doc, img, page.filter == ScanFilter.BLACK_WHITE, f, ocr)
                    img.recycle()
                }
                require(doc.numberOfPages > 0) { "No readable pages" }
                doc.save(output)
            }
            problem
        }

    // --- The index --------------------------------------------------------------------------------

    private fun persist() {
        if (pages.isEmpty()) { index.delete(); return }
        val arr = JSONArray()
        for (p in pages) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("file", p.file.name)
                    .put("w", p.width)
                    .put("h", p.height)
                    .put("quad", JSONArray(p.quad.corners.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }))
                    .put("rotation", p.rotation)
                    .put("filter", p.filter.name)
                    .put("found", p.found),
            )
        }
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "session.json.tmp")
            tmp.writeText(JSONObject().put("pages", arr).toString())
            tmp.renameTo(index)
        }
    }

    private fun restore() {
        val json = runCatching { JSONObject(index.readText()) }.getOrNull() ?: return
        val arr = json.optJSONArray("pages") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val file = File(dir, o.optString("file"))
            val q = o.optJSONArray("quad") ?: continue
            if (!file.exists() || q.length() != 8) continue
            val pts = List(4) { Pt(q.getDouble(it * 2).toFloat(), q.getDouble(it * 2 + 1).toFloat()) }
            val page = ScanPage(
                id = o.getLong("id"),
                file = file,
                width = o.getInt("w"),
                height = o.getInt("h"),
                quad = Quad(pts[0], pts[1], pts[2], pts[3]),
                rotation = o.optInt("rotation"),
                filter = runCatching { ScanFilter.valueOf(o.optString("filter")) }.getOrDefault(ScanFilter.AUTO),
                found = o.optBoolean("found", true),
            )
            pages += page
            lastId = maxOf(lastId, page.id)
        }
    }

    companion object {
        /** Where the scan in progress is kept. */
        fun folder(context: Context) = File(context.cacheDir, "scan/current")
    }
}

/** Keeps the scan across screen rotations. */
class ScanViewModel(app: Application) : AndroidViewModel(app) {
    val session = ScanSession(app, ScanSession.folder(app))
}
