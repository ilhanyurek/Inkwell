package com.office.core.odf

import com.office.core.docx.DocxReader
import com.office.core.pptx.Presentation
import com.office.core.pptx.PptxReader
import com.office.core.sheet.Workbook
import com.office.core.text.TextDocument
import com.office.core.xlsx.XlsxReader
import com.office.core.zip.ZipPackage
import com.office.core.doc.DocReader
import com.office.core.ole.Cfb
import com.office.core.rtf.Rtf
import com.office.core.xls.Lookalike
import com.office.core.xls.XlsReader
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Opens Office Open XML or OpenDocument files, whichever the package turns out to be. */
object OfficeReaders {
    /**
     * Files that can be read but are saved in a newer format: Word/Excel 97-2003 (.doc/.xls), which are OLE compound
     * files rather than zip packages, and web pages, XML and text under such a name.
     */
    fun isLegacy(bytes: ByteArray): Boolean = Cfb.isCfb(bytes) || !isZip(bytes) && !Rtf.isRtf(bytes)

    private fun isZip(b: ByteArray) = b.size > 3 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()

    fun document(bytes: ByteArray): TextDocument = when {
        Cfb.isCfb(bytes) -> DocReader.read(bytes)
        Rtf.isRtf(bytes) -> Rtf.read(bytes)
        else -> (if (isZip(bytes)) null else Lookalike.document(bytes)) ?: document(ZipPackage.read(ByteArrayInputStream(bytes)))
    }

    /** The package a document is in: a file of Word 97-2003 is made into a new one. Null for files that are not packages, such as rich text. */
    fun documentPackage(bytes: ByteArray): ZipPackage? = when {
        Cfb.isCfb(bytes) -> DocReader.convert(bytes)
        isZip(bytes) -> ZipPackage.read(ByteArrayInputStream(bytes))
        else -> null
    }

    fun workbook(bytes: ByteArray): Workbook =
        if (Cfb.isCfb(bytes)) XlsReader.read(bytes)
        else (if (isZip(bytes)) null else Lookalike.workbook(bytes)) ?: workbook(ZipPackage.read(ByteArrayInputStream(bytes)))

    fun document(pkg: ZipPackage): TextDocument = if (Odf.isOdf(pkg)) OdtReader.read(pkg) else DocxReader.read(pkg)
    fun document(input: InputStream): TextDocument = document(input.readBytes())

    fun workbook(pkg: ZipPackage): Workbook = if (Odf.isOdf(pkg)) OdsReader.read(pkg) else XlsxReader.read(pkg)
    fun workbook(input: InputStream): Workbook = workbook(input.readBytes())

    fun presentation(pkg: ZipPackage): Presentation = if (Odf.isOdf(pkg)) OdpReader.read(pkg) else PptxReader.read(pkg)
    fun presentation(input: InputStream): Presentation = presentation(input.readBytes())
    fun presentation(bytes: ByteArray): Presentation =
        if (Cfb.isCfb(bytes)) com.office.core.ppt.PptReader.read(bytes) else presentation(ZipPackage.read(ByteArrayInputStream(bytes)))
}
