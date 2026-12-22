package com.office.app

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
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
 */
class StandInDocuments : DocumentsProvider() {
    lateinit var dir: File
    var queries = 0
    var broken = false
    /** Modes a file can be opened with; some providers do not know how to cut a file off. */
    var modes = setOf("r", "w", "wt", "rw", "rwt")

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
                Document.COLUMN_DISPLAY_NAME -> android.net.Uri.decode(f.name)
                Document.COLUMN_MIME_TYPE -> type(f)
                Document.COLUMN_SIZE -> f.length()
                Document.COLUMN_LAST_MODIFIED -> f.lastModified()
                Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE
                else -> null
            },
        )
    }

    private fun type(f: File) = if (f.isDirectory) Document.MIME_TYPE_DIR else when (f.extension) {
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        "jpg" -> "image/jpeg"
        else -> "application/octet-stream"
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
