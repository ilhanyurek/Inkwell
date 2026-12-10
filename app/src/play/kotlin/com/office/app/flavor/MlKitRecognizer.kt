package com.office.app.flavor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.office.app.scan.OcrBlock
import com.office.app.scan.OcrLine
import com.office.app.scan.OcrResult
import com.office.app.scan.OcrUnavailableException
import com.office.app.scan.OcrWord
import com.office.app.scan.TextRecognizer
import kotlinx.coroutines.tasks.await

/** Google's text recognition for Latin script (English, Turkish and most European languages). */
class MlKitRecognizer(private val context: Context) : TextRecognizer {

    private val client by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override suspend fun recognize(bitmap: Bitmap): OcrResult {
        if (!Flavor.hasPlayServices(context)) throw OcrUnavailableException(OcrUnavailableException.Reason.NO_PLAY_SERVICES)
        val text = try {
            client.process(InputImage.fromBitmap(bitmap, 0)).await()
        } catch (e: MlKitException) {
            // The model comes with Google Play services and may still be downloading.
            val reason = if (e.errorCode == MlKitException.UNAVAILABLE) OcrUnavailableException.Reason.MODEL_DOWNLOADING else OcrUnavailableException.Reason.ENGINE
            throw OcrUnavailableException(reason, e)
        }
        val blocks = text.textBlocks.map { block ->
            OcrBlock(
                block.lines.map { line ->
                    OcrLine(line.elements.map { word -> OcrWord(word.text, word.boundingBox ?: Rect()) })
                },
            )
        }
        return OcrResult(bitmap.width, bitmap.height, blocks)
    }

    override fun close() {
        runCatching { client.close() }
    }
}
