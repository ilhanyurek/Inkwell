package com.office.app.flavor

import android.content.Context
import android.graphics.Bitmap
import androidx.appcompat.app.AppCompatDelegate
import com.googlecode.tesseract.android.TessBaseAPI
import com.office.app.scan.OcrBlock
import com.office.app.scan.OcrLine
import com.office.app.scan.OcrResult
import com.office.app.scan.OcrUnavailableException
import com.office.app.scan.OcrWord
import com.office.app.scan.TextRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Text recognition with Tesseract (open source, runs on the phone). English and Turkish models come with the
 * app; Turkish is used together with English when the app or the phone is in Turkish.
 */
class TesseractRecognizer(private val context: Context) : TextRecognizer {

    private val mutex = Mutex()
    private var api: TessBaseAPI? = null

    override suspend fun recognize(bitmap: Bitmap): OcrResult = withContext(Dispatchers.Default) {
        mutex.withLock {
            val tess = api ?: start().also { api = it }
            tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
            tess.setImage(bitmap)
            // Runs the recognition; the words are then read with the iterator.
            tess.utF8Text
            val blocks = ArrayList<OcrBlock>()
            val lines = ArrayList<OcrLine>()
            val words = ArrayList<OcrWord>()
            fun endLine() { if (words.isNotEmpty()) { lines += OcrLine(words.toList()); words.clear() } }
            fun endBlock() { endLine(); if (lines.isNotEmpty()) { blocks += OcrBlock(lines.toList()); lines.clear() } }
            val it = tess.resultIterator
            if (it != null) {
                try {
                    it.begin()
                    do {
                        if (it.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_PARA)) endBlock()
                        else if (it.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)) endLine()
                        val text = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)?.trim().orEmpty()
                        // Very unsure "words" are mostly specks and lines of the paper.
                        if (text.isNotEmpty() && it.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) >= 30f) {
                            words += OcrWord(text, it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                        }
                    } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                } finally {
                    it.delete()
                }
            }
            endBlock()
            tess.clear()
            OcrResult(bitmap.width, bitmap.height, blocks)
        }
    }

    private fun start(): TessBaseAPI {
        val dir = runCatching { modelsDir() }.getOrElse { throw OcrUnavailableException(OcrUnavailableException.Reason.ENGINE, it) }
        // A phone the engine was not built for has no library to load.
        val tess = try { TessBaseAPI() } catch (e: LinkageError) { throw OcrUnavailableException(OcrUnavailableException.Reason.ENGINE, e) }
        val ok = runCatching { tess.init(dir.path, languages(), TessBaseAPI.OEM_LSTM_ONLY) }.getOrDefault(false)
        if (!ok) {
            runCatching { tess.recycle() }
            throw OcrUnavailableException(OcrUnavailableException.Reason.ENGINE)
        }
        return tess
    }

    private fun languages(): String {
        val language = (AppCompatDelegate.getApplicationLocales()[0] ?: Locale.getDefault()).language
        return if (language == "tr") "tur+eng" else "eng"
    }

    /** Tesseract reads its models from files: they are copied out of the app once (again after an update). */
    private fun modelsDir(): File {
        val root = File(context.filesDir, "tesseract")
        val tessdata = File(root, "tessdata").apply { mkdirs() }
        val marker = File(root, "version")
        if (marker.takeIf { it.exists() }?.readText() == MODELS_VERSION) return root
        for (name in context.assets.list("tessdata").orEmpty()) {
            val tmp = File(tessdata, "$name.tmp")
            context.assets.open("tessdata/$name").use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(tmp.renameTo(File(tessdata, name)))
        }
        marker.writeText(MODELS_VERSION)
        return root
    }

    override fun close() {
        runCatching { api?.recycle() }
        api = null
    }

    private companion object {
        /** Change when the bundled models change. */
        const val MODELS_VERSION = "tessdata_fast-4.1.0:eng,tur"
    }
}
