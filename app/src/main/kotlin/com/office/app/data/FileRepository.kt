package com.office.app.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.office.core.FileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

data class FileInfo(
    val uri: Uri,
    val name: String,
    val size: Long?,
    val mimeType: String?,
    val kind: FileKind?,
    /** The app that shared the file ended the access; this is the copy Inkwell kept ([OpenedCopies]). */
    val fromCopy: Boolean = false,
)

/**
 * Inkwell can no longer read a file it opened before: Android ended its permission ([noPermission], usual for
 * files shared for a short time by another app) or the file was moved or deleted.
 */
class FileAccessException(val noPermission: Boolean, cause: Throwable? = null) : java.io.IOException(cause)

/** All reads and writes of user files go through the Storage Access Framework. */
class FileRepository(private val context: Context) {

    private val resolver: ContentResolver get() = context.contentResolver

    val copies = OpenedCopies(context)

    /** Name, size and type of [uri]. When only Inkwell's own copy of the file can be read, the copy answers for it. */
    suspend fun info(uri: Uri): FileInfo = withContext(Dispatchers.IO) {
        try {
            query(uri)
        } catch (e: FileAccessException) {
            val copy = (if (e.noPermission) copies.get(uri) else null) ?: throw e
            FileInfo(uri, copy.name, copy.file.length(), copy.mime, FileKind.detect(copy.name, copy.mime), fromCopy = true)
        }
    }

    private fun query(uri: Uri): FileInfo {
        var name: String? = null
        var size: Long? = null
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
            } catch (e: SecurityException) {
                throw FileAccessException(noPermission = true, e)
            } catch (_: Exception) {
                // Some providers cannot answer the query but still let the file be read.
            }
            // Without a name, make sure the file can still be read before guessing its type from the address. Some
            // providers still answer for a deleted file, with a size of 0.
            if (name == null || size == 0L) {
                try {
                    resolver.openAssetFileDescriptor(uri, "r")?.close() ?: throw FileNotFoundException(uri.toString())
                } catch (e: SecurityException) {
                    throw FileAccessException(noPermission = true, e)
                } catch (e: FileNotFoundException) {
                    throw FileAccessException(noPermission = grantEnded(uri), e)
                } catch (_: Exception) {
                }
            }
        } else if (uri.scheme == ContentResolver.SCHEME_FILE) {
            uri.path?.let { File(it) }?.let { f ->
                if (!f.exists()) {
                    // Without All files access Android hides other apps' files as if they were not there.
                    val own = f.path.startsWith(context.dataDir.path)
                    throw FileAccessException(noPermission = !own && !DeviceDocuments.allowed(context))
                }
                name = f.name
                size = f.length()
            }
        }
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        val finalName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        return FileInfo(uri, finalName, size, mime, FileKind.detect(finalName, mime))
    }

    /** Whether Inkwell can come back to [uri] after it was closed: files the user picked, folders and own files. */
    fun isLasting(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority == ownAuthority) return true
        val tree = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        return resolver.persistedUriPermissions.any { p ->
            p.isReadPermission && (p.uri == uri ||
                tree != null && p.uri.authority == uri.authority && runCatching { DocumentsContract.getTreeDocumentId(p.uri) }.getOrNull() == tree)
        }
    }

    /** Another app shared [uri] for a short time and that time is over, or the file was deleted together with its access. */
    fun grantEnded(uri: Uri): Boolean = !isLasting(uri) &&
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED

    /** Keeps a copy of a file whose access will end, so the recent list can open it later. */
    suspend fun keepCopy(info: FileInfo) = withContext(Dispatchers.IO) {
        if (!info.fromCopy && !isLasting(info.uri)) copies.keep(info.uri, info.name, info.mimeType) { resolver.openInputStream(info.uri) }
    }

    /** Whether the storage of [uri] is there: a memory card that was taken out does not mean its files are gone. */
    fun storageAvailable(uri: Uri): Boolean {
        val path = DeviceDocuments.pathOf(context, uri) ?: return true
        val volume = Regex("^/storage/([^/]+)").find(path)?.groupValues?.get(1) ?: return true
        if (volume == "emulated" || volume == "home" || volume == "self") return true
        return context.getExternalFilesDirs(null).any { it != null && it.path.startsWith("/storage/$volume/") }
    }

    /**
     * Whether a file of the recent list can never be opened again from there: it was moved, renamed or deleted, or
     * its access ended without a copy. When in doubt (an online drive, a missing memory card) the answer is no.
     */
    suspend fun isGone(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val local = uri.scheme == ContentResolver.SCHEME_FILE || uri.authority == ownAuthority || uri.authority in LOCAL_AUTHORITIES
        if (!local && isLasting(uri)) return@withContext false
        try {
            info(uri)
            false
        } catch (e: FileAccessException) {
            if (e.noPermission) uri.scheme == ContentResolver.SCHEME_CONTENT && !isLasting(uri)
            else local && storageAvailable(uri)
        } catch (_: Exception) {
            false
        }
    }

    /** Opens [uri] for reading, or Inkwell's copy of it when the access has ended. */
    fun openInput(uri: Uri): InputStream = try {
        resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
    } catch (e: Exception) {
        copyFor(uri, e).inputStream()
    }

    fun openDescriptor(uri: Uri): ParcelFileDescriptor = try {
        resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
    } catch (e: Exception) {
        ParcelFileDescriptor.open(copyFor(uri, e), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun copyFor(uri: Uri, cause: Exception): File =
        (if (cause is SecurityException && !isLasting(uri) || grantEnded(uri)) copies.get(uri)?.file else null) ?: throw cause

    /** An address other apps can be given for [uri]: a kept copy is handed over from the exports folder. */
    fun shareable(uri: Uri): Uri {
        val copy = (if (grantEnded(uri)) copies.get(uri) else null) ?: return uri
        val out = File(exportsDir(), copy.name.replace(Regex("[/\\\\:*?\"<>|\\u0000]"), "_"))
        return runCatching { copy.file.copyTo(out, overwrite = true); Uri.fromFile(out) }.getOrDefault(uri)
    }

    suspend fun readBytes(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        openInput(uri).use { it.readBytes() }
    }

    suspend fun writeBytes(uri: Uri, bytes: ByteArray) = write(uri) { it.write(bytes) }

    /** Copies [file] to [uri] piece by piece, so its size does not matter. */
    suspend fun writeFile(uri: Uri, file: File) = write(uri) { out -> file.inputStream().use { it.copyTo(out) } }

    private suspend fun write(uri: Uri, content: (java.io.OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        // "wt" truncates; some providers only support "w", which also truncates on most of them.
        val stream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri, "w")
            ?: throw FileNotFoundException(uri.toString())
        stream.use(content)
        copies.update(uri, content)
        // A file found by "Find all documents": keep its size and date right in Android's media index.
        if (uri.scheme == ContentResolver.SCHEME_FILE) uri.path?.let { onFileWritten?.invoke(it) }
    }

    /** Called after a file of the phone's storage (a file: address) was written. */
    var onFileWritten: ((String) -> Unit)? = null

    /** Copies a document into the cache so APIs needing a seekable file (PdfRenderer) can use it. */
    suspend fun copyToCache(uri: Uri, name: String): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "open").apply { mkdirs() }
        val target = File(dir, "${uri.toString().hashCode().toUInt()}_${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        openInput(uri).use { input -> target.outputStream().use { input.copyTo(it) } }
        target
    }

    fun exportsDir(): File = File(context.cacheDir, "exports").apply { mkdirs() }

    fun takePersistablePermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
            .recoverCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * Whether Android lets Inkwell write to [uri] now. A file opened from another app may allow it only until it is
     * closed, and a file of an opened folder has the permission of its folder.
     */
    fun canWrite(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_FILE || uri.authority == ownAuthority ||
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private val ownAuthority = "${context.packageName}.files"

    private companion object {
        /** Providers of the phone's own storage: when they say a file is not there, it is not. */
        val LOCAL_AUTHORITIES = setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "com.android.providers.media.documents",
            "media",
        )
    }
}
