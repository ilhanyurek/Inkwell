package com.office.core.doc

import com.office.core.docx.DocxReader
import com.office.core.text.TextDocument
import com.office.core.zip.ZipPackage

/** A legacy file is password protected; the app shows its own message for this. */
class EncryptedFileException : Exception("The file is password protected")

/** Reads Word 97-2003 (.doc) files by making a .docx file of them. */
object DocReader {
    /** The document as a .docx package, with its styles, lists, tables, pictures, headers and notes. */
    fun convert(bytes: ByteArray): ZipPackage = DocConverter(bytes).convert()

    fun read(bytes: ByteArray): TextDocument = DocxReader.read(convert(bytes))
}
