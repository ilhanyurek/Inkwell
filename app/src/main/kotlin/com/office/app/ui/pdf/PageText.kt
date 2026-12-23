package com.office.app.ui.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/**
 * Reads the text of pages. The library takes it for granted that text is upright on the page as it is shown, and tears
 * the words of a page that lies on its side apart. Here every letter counts as if its page was turned the way it runs.
 */
internal open class PageText : PDFTextStripper() {

    override fun processTextPosition(text: TextPosition) {
        val way = text.dir.toInt()
        super.processTextPosition(
            if (way == text.rotation) text else TextPosition(
                way, text.pageWidth, text.pageHeight, text.textMatrix, text.endX, text.endY, text.height, text.individualWidths[0],
                text.widthOfSpace, text.unicode, text.characterCodes, text.font, text.fontSize, text.fontSizeInPt.toInt(),
            ),
        )
    }

    /** The text of page [index]; empty when it cannot be read. */
    fun read(doc: PDDocument, index: Int): String {
        startPage = index + 1
        endPage = index + 1
        return runCatching { getText(doc) }.getOrDefault("")
    }
}
