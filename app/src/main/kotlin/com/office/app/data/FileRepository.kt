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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

data class FileInfo(
    val uri: Uri,
    val name: String,
    val size: Long?,
    val mimeType: String?,
    val kind: FileKind?,
    /** The app that shared the file ended the access; this is the copy Inkwell kept ([OpenedCopies]). */
    val fromCopy: Boolean = false,
    /** A Google document: what is open is a copy in another format, and changes are saved as a new file. */
    val converted: Boolean = false,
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
    private val online = OnlineFiles(context)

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
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null)?.use { c ->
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
            online.copyType(uri)?.let { type ->
                // Google's own documents have no ending; their copy gets the one of its type.
                val ending = FileKind.extensionOf(type)
                val shown = name?.let { if (ending == null || it.endsWith(".$ending", ignoreCase = true)) it else "$it.$ending" } ?: "file.$ending"
                return FileInfo(uri, shown, null, type, FileKind.detect(shown, type), converted = true)
            }
            // Without a name, make sure the file can still be read before guessing its type from the address. Some
            // providers still answer for a deleted file, with a size of 0. (A new file in an online drive is empty, too.)
            if (name == null || size == 0L && !online.isOnline(uri)) {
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

    /**
     * [info] with the type the content shows: files without an ending, or with a wrong one, are opened as what they are.
     * A file that cannot be read now keeps its type; the editor says what is wrong.
     */
    suspend fun checked(info: FileInfo): FileInfo = withContext(Dispatchers.IO) {
        val head = runCatching { openInput(info.uri).use { read(it, HEAD) } }.getOrNull() ?: return@withContext info
        val kind = runCatching {
            FileKind.check(info.kind, head) {
                if ((info.size ?: 0) > MAX_CHECKED) null else openInput(info.uri).use { read(it, MAX_CHECKED + 1) }.takeIf { it.size <= MAX_CHECKED }
            }
        }.getOrDefault(info.kind)
        if (kind == info.kind) info else info.copy(kind = kind)
    }

    /** The first [limit] bytes, or all of them when there are fewer. */
    private fun read(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /** Whether [uri] is in an online drive, whose files have to be fetched before they can be read. */
    fun isOnline(uri: Uri): Boolean = online.isOnline(uri)

    /** Whether [uri] is a document without content of its own (Google Docs): it is read as a copy and cannot be written. */
    fun isConverted(uri: Uri): Boolean = online.copyType(uri) != null

    /**
     * Gets the content of an online drive's file once; until it is [release]d, everything that reads it works from there and
     * does not wait for the network again. Files on the phone need nothing of the kind.
     */
    suspend fun fetch(uri: Uri) = withContext(Dispatchers.IO) {
        if (!isOnline(uri) && !isConverted(uri)) return@withContext
        try {
            online.fetch(uri) { ensureActive() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Access that ended has its own way: the kept copy, or choosing the file again.
            if (grantEnded(uri)) { if (copies.get(uri) == null) throw FileAccessException(noPermission = true, e) }
            else throw FileUnreachableException(e)
        }
    }

    /** The file was closed: the next time its content comes from the drive again. */
    fun release(uri: Uri) = online.release(uri)

    /** The picture an online drive has of a file that is not open; reading the file for it would mean fetching it. */
    fun onlinePicture(uri: Uri, width: Int): android.graphics.Bitmap? = online.picture(uri, width)

    /** Whether reading [uri] now means fetching it from the internet. */
    fun isAway(uri: Uri): Boolean = (isOnline(uri) || isConverted(uri)) && online.copy(uri) == null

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
        if (!info.fromCopy && !isLasting(info.uri)) copies.keep(info.uri, info.name, info.mimeType) { openNow(info.uri) }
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
        openNow(uri)
    } catch (e: Exception) {
        copyFor(uri, e).inputStream()
    }

    private fun openNow(uri: Uri): InputStream = online.copy(uri)?.inputStream() ?: online.open(uri)

    fun openDescriptor(uri: Uri): ParcelFileDescriptor = try {
        val type = online.copyType(uri)
        val copy = online.copy(uri)
        when {
            copy != null -> ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
            type != null -> online.openCopy(uri, type).parcelFileDescriptor
            else -> resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
        }
    } catch (e: Exception) {
        ParcelFileDescriptor.open(copyFor(uri, e), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun copyFor(uri: Uri, cause: Exception): File =
        (if (cause is SecurityException && !isLasting(uri) || grantEnded(uri)) copies.get(uri)?.file else null) ?: throw cause

    /** An address other apps can be given for [uri]: a kept copy is handed over from the exports folder. */
    fun shareable(uri: Uri): Uri {
        val copy = (if (grantEnded(uri)) copies.get(uri) else null) ?: return uri
        val out = exportFile(copy.name)
        return runCatching { copy.file.copyTo(out, overwrite = true); Uri.fromFile(out) }.getOrDefault(uri)
    }

    /** Like [shareable], for files that first have to be made: other apps cannot read a Google document, so they get the copy. */
    suspend fun toHandOver(uri: Uri): Uri = withContext(Dispatchers.IO) {
        // Files in the app's own folders are nothing other apps could be given an address of.
        val own = (isBelow(uri, context.filesDir) || isBelow(uri, context.cacheDir)) && !isBelow(uri, exportsDir())
        if (!isConverted(uri) && !own) return@withContext uri
        val out = exportFile(query(uri).name)
        openInput(uri).use { input -> out.outputStream().use { input.copyTo(it) } }
        Uri.fromFile(out)
    }

    suspend fun readBytes(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        openInput(uri).use { it.readBytes() }
    }

    suspend fun writeBytes(uri: Uri, bytes: ByteArray) = write(uri) { it.write(bytes) }

    /** Copies [file] to [uri] piece by piece, so its size does not matter. */
    suspend fun writeFile(uri: Uri, file: File) = write(uri) { out -> file.inputStream().use { it.copyTo(out) } }

    /** Runs [write], which is to fill [uri], a file the system has just made. When that fails or is ended, the empty file goes as well. */
    suspend fun <T> filling(uri: Uri, write: suspend () -> T): T = try {
        write()
    } catch (e: Throwable) {
        dropEmpty(uri)
        throw e
    }

    /** Copies [file] to [uri], a file the system has just made for it. */
    suspend fun writeNew(uri: Uri, file: File) = filling(uri) { writeFile(uri, file) }

    /** Deletes the file at [uri] if nothing is in it. */
    suspend fun dropEmpty(uri: Uri) = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { if (info(uri).size == 0L && isEmpty(uri)) DocumentsContract.deleteDocument(resolver, uri) }
        Unit
    }

    private fun isEmpty(uri: Uri): Boolean = resolver.openInputStream(uri)?.use { it.read() < 0 } == true

    /** Writes what [content] puts out to [uri]. It is asked again for a copy that is kept of the file. */
    suspend fun write(uri: Uri, content: (OutputStream) -> Unit) {
        withContext(Dispatchers.IO) {
            val size = replaced(uri, content) ?: overwritten(uri, content)
            copies.update(uri, content)
            online.update(uri, content)
            onWritten?.invoke(uri, size)
        }
    }

    /**
     * Writes a file of the phone's storage beside the old one and puts it in its place when it is complete, so a full
     * disk does not cost the old content. Null when that is not possible there.
     */
    private fun replaced(uri: Uri, content: (OutputStream) -> Unit): Long? {
        val target = uri.path?.takeIf { uri.scheme == ContentResolver.SCHEME_FILE }?.let { File(it) } ?: return null
        if (target.exists() && !target.canWrite()) return null
        val new = File(target.parentFile, ".${target.name}.new")
        val out = runCatching { new.outputStream() }.getOrNull() ?: return null
        try {
            out.use { content(it); it.fd.sync() }
            val size = new.length()
            return if (new.renameTo(target)) size else null
        } finally {
            new.delete()
        }
    }

    private fun overwritten(uri: Uri, content: (OutputStream) -> Unit): Long {
        // "wt" cuts the old content off; some providers only know "rwt" or "w".
        val stream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: runCatching { resolver.openOutputStream(uri, "rwt") }.getOrNull()
            ?: resolver.openOutputStream(uri, "w")
            ?: throw FileNotFoundException(uri.toString())
        val counter = Counter(stream)
        counter.use {
            // A shorter file must not end with the rest of the longer one that was there.
            (stream as? java.io.FileOutputStream)?.let { f -> runCatching { f.channel.truncate(0) } }
            content(it)
        }
        return counter.count
    }

    private class Counter(private val out: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    /** Called after a file was written, with its new size. */
    var onWritten: ((Uri, Long) -> Unit)? = null

    /**
     * Copies a document into the cache so APIs needing a seekable file (PdfRenderer) can use it. A copy that is still
     * open somewhere keeps its content: the new one only takes its name.
     */
    suspend fun copyToCache(uri: Uri, name: String): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "open").apply { mkdirs() }
        val target = File(dir, "${uri.toString().hashCode().toUInt()}_${name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)}")
        val new = File.createTempFile("copy", ".tmp", dir)
        try {
            openInput(uri).use { input -> new.outputStream().use { input.copyTo(it) } }
            if (!new.renameTo(target)) new.copyTo(target, overwrite = true)
        } finally {
            new.delete()
        }
        target
    }

    /** Deletes copies and exports of earlier days; called once at start, before anything is opened. */
    suspend fun tidyCache() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        for ((folder, days) in listOf("open" to 1, "online" to 1, "tools" to 1, UNPACKED to 1, "exports" to 7)) {
            val top = File(context.cacheDir, folder)
            // A folder is only deleted once it is empty.
            top.walkBottomUp().filter { it != top && now - it.lastModified() > days * 86_400_000L }.forEach { it.delete() }
        }
    }

    fun exportsDir(): File = File(context.cacheDir, "exports").apply { mkdirs() }

    /** A file to hand to other apps, named like the one it is made from; with [extension] in place of its own if given. */
    fun exportFile(name: String, extension: String? = null): File {
        val clean = safeFileName(name)
        return File(exportsDir(), if (extension == null) clean else safeFileName(clean.substringBeforeLast('.') + "." + extension))
    }

    fun takePersistablePermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
            .recoverCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * Whether Android lets Inkwell write to [uri] now. A file opened from another app may allow it only until it is
     * closed, and a file of an opened folder has the permission of its folder.
     */
    fun canWrite(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_FILE && !isUnpacked(uri) || uri.authority == ownAuthority ||
        !isConverted(uri) && context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Whether changes to [uri] can only be saved as a new file: its access ended, or it is a copy of a Google document or out of an archive. */
    fun needsNewPlace(uri: Uri): Boolean = grantEnded(uri) || isConverted(uri) || isUnpacked(uri)

    /** Whether [uri] is a copy of a file in an archive. It is only there for a while: the system may empty the cache at any time. */
    fun isUnpacked(uri: Uri): Boolean = isBelow(uri, File(context.cacheDir, UNPACKED))

    /** Where the file [path] of the archive [archive] is unpacked to; files of the same name in other folders have places of their own. */
    fun unpacked(archive: Uri, path: String): File {
        val dir = File(context.cacheDir, "$UNPACKED/${archive.toString().hashCode().toUInt()}/${path.hashCode().toUInt()}").apply { mkdirs() }
        return File(dir, safeFileName(path.substringAfterLast('/')))
    }

    private fun isBelow(uri: Uri, dir: File): Boolean =
        uri.scheme == ContentResolver.SCHEME_FILE && uri.path?.let { File(it).canonicalPath.startsWith(dir.canonicalPath + File.separator) } == true

    private val ownAuthority = "${context.packageName}.files"

    private companion object {
        /** How much of a file is looked at to find out its type, and how much of it when that is not enough. */
        const val HEAD = 64 * 1024
        const val MAX_CHECKED = 100 * 1024 * 1024

        /** The folder of files taken out of archives. */
        const val UNPACKED = "archives"

        /** Providers of the phone's own storage: when they say a file is not there, it is not. */
        val LOCAL_AUTHORITIES = setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "com.android.providers.media.documents",
            "media",
        )
    }
}

/** [name] without the signs file systems do not take, and not longer than they allow in any script. Its ending stays. */
fun safeFileName(name: String): String {
    val clean = name.replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F\\u007F]"), "_").trim()
    val ending = clean.substringAfterLast('.', "").takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }?.let { ".$it" }.orEmpty()
    val stem = StringBuilder(clean.removeSuffix(ending).trimEnd('.', ' '))
    // Names may have 255 bytes; letters of many languages take two or three of them, and something may be added.
    while (stem.toString().toByteArray().size > 180) stem.setLength(stem.offsetByCodePoints(stem.length, -1))
    return stem.toString().trimEnd().ifEmpty { "Inkwell" } + ending
}
