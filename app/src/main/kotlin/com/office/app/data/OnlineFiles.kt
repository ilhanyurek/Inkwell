package com.office.app.data

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Point
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.office.core.FileKind
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** An online drive did not hand out the content of a file: most often because there is no connection. */
class FileUnreachableException(cause: Throwable) : java.io.IOException(cause)

/**
 * Files of online drives (Google Drive, OneDrive, Dropbox and others), which their apps offer in Android's file picker. Their
 * content has to be fetched first. While such a file is open, everything that reads it works from one copy.
 *
 * Google Docs, Sheets and Slides have no content of their own; Android calls such documents virtual. Drive hands out a copy
 * in another format, so they can be read, but not written.
 */
internal class OnlineFiles(private val context: Context) {
    private val resolver: ContentResolver get() = context.contentResolver
    private val dir get() = File(context.cacheDir, "online").apply { mkdirs() }
    private val fetched = ConcurrentHashMap<Uri, File>()

    /** The type each document is read as; empty for ordinary files, which are read as they are. */
    private val copyTypes = ConcurrentHashMap<Uri, String>()

    fun isOnline(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority.orEmpty().let { a -> DRIVES.any { a.startsWith(it) } }

    /** The type in which the copy of a virtual document comes, or null for every other file. */
    fun copyType(uri: Uri): String? {
        if (!isDocument(uri)) return null
        val known = copyTypes[uri] ?: runCatching { ask(uri) }.getOrNull()?.also { copyTypes[uri] = it }
        return known?.ifEmpty { null }
    }

    private fun isDocument(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_CONTENT && uri.pathSegments.let { p ->
        p.size == 2 && p[0] == "document" || p.size == 4 && p[0] == "tree" && p[2] == "document"
    }

    /** Asks the drive about [uri]; null when it does not answer. */
    private fun ask(uri: Uri): String? {
        val (type, flags) = resolver.query(uri, arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS), null, null)?.use { c ->
            val t = c.getColumnIndex(Document.COLUMN_MIME_TYPE)
            val f = c.getColumnIndex(Document.COLUMN_FLAGS)
            if (!c.moveToFirst()) null else (if (t < 0) null else c.getString(t)).orEmpty() to (if (f < 0) 0 else c.getInt(f))
        } ?: return null
        if (flags and Document.FLAG_VIRTUAL_DOCUMENT == 0 && !type.startsWith(GOOGLE)) return ""
        val offered = runCatching { resolver.getStreamTypes(uri, "*/*") }.getOrNull().orEmpty().map { it.lowercase() }
        return FORMATS.firstOrNull { it in offered }
            ?: offered.firstOrNull { FileKind.detect(null, it) != null }
            ?: when (type.removePrefix(GOOGLE)) {
                "document" -> FileKind.DOCUMENT.primaryMime
                "spreadsheet" -> FileKind.SPREADSHEET.primaryMime
                "presentation" -> FileKind.PRESENTATION.primaryMime
                else -> FileKind.PDF.primaryMime
            }
    }

    /** Opens [uri] where it is, a virtual document as a copy in its [copyType]. */
    fun open(uri: Uri): InputStream {
        val type = copyType(uri) ?: return resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        return openCopy(uri, type).createInputStream()
    }

    fun openCopy(uri: Uri, type: String): AssetFileDescriptor =
        resolver.openTypedAssetFileDescriptor(uri, type, null) ?: throw FileNotFoundException(uri.toString())

    /** The copy of the open file [uri], if it was fetched. */
    fun copy(uri: Uri): File? = fetched[uri]?.takeIf { it.isFile }

    /** Gets the whole content of [uri] now; [goOn] is asked between the pieces and throws when it is no longer needed. */
    fun fetch(uri: Uri, goOn: () -> Unit) {
        val new = File.createTempFile("get", ".tmp", dir)
        try {
            open(uri).use { input ->
                new.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        goOn()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                }
            }
            place(uri, new)
        } finally {
            new.delete()
        }
    }

    /** The user saved the file: its copy gets the same [content]. */
    fun update(uri: Uri, content: (OutputStream) -> Unit) {
        if (fetched[uri] == null) return
        val new = runCatching { File.createTempFile("new", ".tmp", dir) }.getOrNull()
        try {
            new!!.outputStream().use(content)
            place(uri, new)
        } catch (_: Exception) {
            release(uri)
        } finally {
            new?.delete()
        }
    }

    private fun place(uri: Uri, new: File) {
        val target = File(dir, DraftStore.keyFor(uri))
        if (!new.renameTo(target)) throw java.io.IOException("Cannot keep the copy")
        fetched[uri] = target
    }

    /** The file was closed. */
    fun release(uri: Uri) {
        fetched.remove(uri)?.delete()
    }

    /** The small picture its drive has of [uri]; the file itself is not fetched for it. */
    fun picture(uri: Uri, width: Int): Bitmap? =
        runCatching { DocumentsContract.getDocumentThumbnail(resolver, uri, Point(width, width * 3 / 2), null) }.getOrNull()

    private companion object {
        const val GOOGLE = "application/vnd.google-apps."

        /** What a copy is best taken as: first what can be edited, then what can only be read. */
        val FORMATS = listOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "rtf", "doc", "xls", "ppt", "pdf", "epub", "md", "csv", "txt").mapNotNull { FileKind.mimeOf("x.$it") }

        /** How the addresses of online drives begin. */
        val DRIVES = listOf(
            "com.google.android.apps.docs.", "com.microsoft.skydrive", "com.dropbox.", "com.box.", "org.nextcloud", "com.nextcloud", "com.owncloud",
            "org.owncloud", "mega.privacy.", "com.pcloud.", "me.proton.", "ch.protonmail.", "com.infomaniak.", "com.synology.", "com.amazon.clouddrive", "ru.yandex.disk", "ru.mail.cloud",
        )
    }
}
