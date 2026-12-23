package com.office.app.ui.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.DecryptionMaterial
import com.tom_roush.pdfbox.pdmodel.encryption.PDEncryption
import com.tom_roush.pdfbox.pdmodel.encryption.SecurityHandler
import java.io.File
import java.security.SecureRandom

/**
 * The protection of a PDF: its passwords, what they allow, and how it is encrypted. The app works on readable copies;
 * whatever leaves it is locked again as the file was, so that both passwords go on working though only one is known.
 */
class PdfLock private constructor(
    private val entries: COSDictionary,
    private val key: ByteArray,
    private val keyLength: Int,
    private val aes: Boolean,
    private val metadata: Boolean,
    private val streams: COSName?,
    private val strings: COSName?,
    /** The passwords of older files only fit together with the file's own name. */
    private val fileId: ByteArray,
    private val password: String,
) {
    /** Writes [plain] to [target] with this protection. A file that still has its own is copied as it is. */
    fun write(plain: File, target: File) {
        PdfTools.load(plain, password).use { doc ->
            if (doc.isEncrypted) {
                plain.copyTo(target, overwrite = true)
            } else {
                close(doc)
                doc.save(target)
            }
        }
    }

    /** Has [doc] saved with this protection, after which it can no longer be used. */
    private fun close(doc: PDDocument) {
        val second = (doc.document.documentID?.takeIf { it.size() > 1 }?.getObject(1) as? COSString)?.bytes ?: ByteArray(16).also(SecureRandom()::nextBytes)
        doc.document.documentID = COSArray().apply {
            add(COSString(fileId))
            add(COSString(second))
        }
        val encryption = PDEncryption(copy(entries) as COSDictionary)
        encryption.securityHandler = SameKey()
        doc.setEncryptionDictionary(encryption)
        doc.document.encryptionDictionary = encryption.cosObject
    }

    /** Encrypts with the key the file already has, instead of making a new one from new passwords. */
    private inner class SameKey : SecurityHandler() {
        init {
            setEncryptionKey(key)
            setKeyLength(this@PdfLock.keyLength)
            isAES = aes
        }

        override fun hasProtectionPolicy() = true
        override fun prepareDocumentForEncryption(doc: PDDocument) = Unit
        override fun prepareForDecryption(encryption: PDEncryption, documentIDArray: COSArray, decryptionMaterial: DecryptionMaterial) = Unit

        override fun encryptStream(stream: COSStream, objNum: Long, genNum: Int) {
            val type = stream.getCOSName(COSName.TYPE)
            if (streams == COSName.IDENTITY || type == COSName.XREF || type == COSName.METADATA && !metadata) return
            super.encryptStream(stream, objNum, genNum)
        }

        override fun encryptString(string: COSString, objNum: Long, genNum: Int) {
            if (strings != COSName.IDENTITY) super.encryptString(string, objNum, genNum)
        }
    }

    companion object {
        /** The protection of [doc], which was opened with [password]; null when it has none. */
        fun of(doc: PDDocument, password: String): PdfLock? {
            if (!doc.isEncrypted) return null
            val e = doc.encryption
            val handler = e.securityHandler
            return PdfLock(
                entries = copy(e.cosObject) as COSDictionary,
                key = handler.encryptionKey.clone(),
                keyLength = handler.keyLength,
                aes = handler.isAES,
                metadata = e.isEncryptMetaData,
                streams = e.streamFilterName.takeIf { e.version >= 4 },
                strings = e.stringFilterName.takeIf { e.version >= 4 },
                fileId = (doc.document.documentID?.takeIf { it.size() > 0 }?.getObject(0) as? COSString)?.bytes ?: ByteArray(0),
                password = password,
            )
        }

        /**
         * Opens [file] and writes a readable copy to [plain]. Returns the protection it had, or null when it had none;
         * then the copy is the same file unless it is to be [rewrite]n. Throws when [password] does not open it.
         */
        fun open(file: File, password: String, plain: File, rewrite: Boolean = false): PdfLock? = PdfTools.load(file, password).use { doc ->
            val lock = of(doc, password)
            if (lock == null && !rewrite) {
                if (file != plain) file.copyTo(plain, overwrite = true)
            } else {
                doc.isAllSecurityToBeRemoved = true
                PdfTools.saveInPlace(doc, plain)
            }
            lock
        }

        private fun copy(o: COSBase?): COSBase? = when (o) {
            is COSDictionary -> COSDictionary().also { d -> o.keySet().forEach { k -> d.setItem(k, copy(o.getDictionaryObject(k))) } }
            is COSArray -> COSArray().also { a -> for (i in 0 until o.size()) a.add(copy(o.getObject(i))) }
            is COSString -> COSString(o.bytes.clone())
            else -> o
        }
    }
}
