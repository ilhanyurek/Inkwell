package com.office.app.scan

import android.graphics.Bitmap
import android.graphics.Rect
import java.io.Closeable

/** A recognised word and where it is, in pixels of the recognised image. */
data class OcrWord(val text: String, val box: Rect)

data class OcrLine(val words: List<OcrWord>) {
    val text: String get() = words.joinToString(" ") { it.text }
}

/** A block of lines that belong together (a paragraph or a column). */
data class OcrBlock(val lines: List<OcrLine>)

/** The text of one image: blocks of lines of words. */
data class OcrResult(val width: Int, val height: Int, val blocks: List<OcrBlock>) {
    val text: String get() = blocks.joinToString("\n\n") { b -> b.lines.joinToString("\n") { it.text } }
    val isEmpty: Boolean get() = blocks.all { b -> b.lines.all { l -> l.words.isEmpty() } }
}

/** Text recognition cannot run here, with a reason the user can act on. */
class OcrUnavailableException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason {
        /** Google Play services are missing or too old (Play build). */
        NO_PLAY_SERVICES,

        /** Google Play services are still downloading the recognition model (Play build). */
        MODEL_DOWNLOADING,

        /** The recognition engine could not start. */
        ENGINE,
    }
}

/** Reads the text in images. The open-source build uses Tesseract, the Play build Google's ML Kit. */
interface TextRecognizer : Closeable {
    /** Recognises the text of [bitmap]; throws [OcrUnavailableException] when recognition cannot run. */
    suspend fun recognize(bitmap: Bitmap): OcrResult
}
