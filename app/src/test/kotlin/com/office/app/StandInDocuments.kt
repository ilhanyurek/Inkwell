package com.office.app

import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException

/**
 * A place for documents such as the phone's own storage or an online drive; its files are those of [dir]. Letters the build
 * machine's file system may not know are written as in web addresses: "%C3%87" is shown as "Ç".
 *
 * Files ending in .gdoc, .gsheet, .gslides and .gdraw stand for Google's own documents: they are shown without the ending,
 * have no content of their own and are handed out as a copy in one of [exports].
 */
class StandInDocuments : DocumentsProvider() {
    lateinit var dir: File
    var queries = 0
    var broken = false
    /** Modes a file can be opened with; some providers do not know how to cut a file off. */
    var modes = setOf("r", "w", "wt", "rw", "rwt")
    /** Names and sizes are known, but no content can be fetched. */
    var offline = false
    /** How often the content of a file was asked for. */
    var reads = 0
    /** Whoever wants to read a file waits for this. */
    @Volatile var hold: java.util.concurrent.CountDownLatch? = null
    /** What the copy of a Google document can be had as; null leaves it to the type of the document. */
    var exports: Array<String>? = null

    override fun onCreate() = true
    private fun file(id: String) = if (id == "root") dir else File(dir, id)
    private fun id(f: File) = if (f == dir) "root" else f.relativeTo(dir).path

    private fun columns(p: Array<String>?) =
        p ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

    private fun add(c: MatrixCursor, f: File) {
        val row = c.newRow()
        for (name in c.columnNames) row.add(
            name,
            when (name) {
                Document.COLUMN_DOCUMENT_ID -> id(f)
                Document.COLUMN_DISPLAY_NAME -> android.net.Uri.decode(if (isGoogle(f)) f.nameWithoutExtension else f.name)
                Document.COLUMN_MIME_TYPE -> type(f)
                Document.COLUMN_SIZE -> if (isGoogle(f)) null else f.length()
                Document.COLUMN_LAST_MODIFIED -> f.lastModified()
                Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE or
                    if (isGoogle(f)) Document.FLAG_VIRTUAL_DOCUMENT else Document.FLAG_SUPPORTS_WRITE
                else -> null
            },
        )
    }

    private fun type(f: File) = if (f.isDirectory) Document.MIME_TYPE_DIR else when (f.extension) {
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "jpg" -> "image/jpeg"
        "gdoc" -> "application/vnd.google-apps.document"
        "gsheet" -> "application/vnd.google-apps.spreadsheet"
        "gslides" -> "application/vnd.google-apps.presentation"
        "gdraw" -> "application/vnd.google-apps.drawing"
        else -> "application/octet-stream"
    }

    private fun isGoogle(f: File) = type(f).startsWith("application/vnd.google-apps.")

    override fun getDocumentStreamTypes(documentId: String, mimeTypeFilter: String): Array<String> {
        val f = file(documentId)
        val all = if (!isGoogle(f)) arrayOf(type(f)) else exports ?: when (f.extension) {
            "gdoc" -> arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            "gsheet" -> arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
            "gslides" -> arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
            else -> arrayOf("image/png", "application/pdf")
        }
        return all.filter { android.content.ClipDescription.compareMimeTypes(it, mimeTypeFilter) }.toTypedArray()
    }

    override fun openTypedDocument(documentId: String, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?): AssetFileDescriptor {
        reads++
        if (offline || getDocumentStreamTypes(documentId, mimeTypeFilter).isEmpty()) throw FileNotFoundException(documentId)
        return AssetFileDescriptor(ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID)).apply { addRow(arrayOf("root", "root")) }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        val f = file(documentId)
        if (broken || !f.exists()) throw FileNotFoundException(documentId)
        return MatrixCursor(columns(projection)).also { add(it, f) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor {
        queries++
        if (broken) throw FileNotFoundException(parentDocumentId)
        return MatrixCursor(columns(projection)).also { c -> file(parentDocumentId).listFiles().orEmpty().sortedByDescending { it.name }.forEach { add(c, it) } }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) = file(documentId).path.startsWith(file(parentDocumentId).path)

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode !in modes) throw IllegalArgumentException("Unsupported mode: $mode")
        if (mode == "r") { reads++; hold?.await() }
        if (offline || isGoogle(file(documentId))) throw FileNotFoundException(documentId)
        val flags = if (mode == "w") ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file(documentId), flags)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val to = File(file(documentId).parentFile, displayName)
        check(file(documentId).renameTo(to))
        return id(to)
    }

    override fun deleteDocument(documentId: String) { check(file(documentId).deleteRecursively()) }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String =
        id(File(file(parentDocumentId), displayName).also { if (mimeType == Document.MIME_TYPE_DIR) it.mkdirs() else it.createNewFile() })

    companion object {
        const val AUTHORITY = "com.example.documents"

        fun start(dir: File, authority: String = AUTHORITY): StandInDocuments {
            val info = ProviderInfo().apply {
                this.authority = authority
                name = StandInDocuments::class.java.name
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
                packageName = "com.example.documents"
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.example.documents" }
            }
            return Robolectric.buildContentProvider(StandInDocuments::class.java).create(info).get().also { it.dir = dir }
        }

        fun tree(authority: String = AUTHORITY) = DocumentsContract.buildTreeDocumentUri(authority, "root")!!
        fun document(id: String, authority: String = AUTHORITY) = DocumentsContract.buildDocumentUri(authority, id)!!
    }
}
