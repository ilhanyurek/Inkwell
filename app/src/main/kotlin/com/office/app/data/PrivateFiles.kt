package com.office.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Files kept in the app's own storage, where other apps and file managers cannot see them. They are
 * shown behind the app lock and never added to the recent files list.
 */
class PrivateFiles(private val context: Context) {

    val dir: File get() = File(context.filesDir, "private").apply { mkdirs() }

    private val _files = MutableStateFlow<List<File>>(emptyList())
    val files: StateFlow<List<File>> = _files.asStateFlow()

    fun refresh() {
        _files.value = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
    }

    fun isPrivate(uri: Uri): Boolean =
        uri.scheme == "file" && uri.path?.let { File(it).canonicalPath.startsWith(dir.canonicalPath + File.separator) } == true

    /** Copies [uris] in; with [move], also deletes the originals where their app allows. Returns how many originals stayed. */
    suspend fun add(uris: List<Uri>, move: Boolean): Int = withContext(Dispatchers.IO) {
        var kept = 0
        for (uri in uris) {
            val name = displayName(uri)
            val target = unique(name)
            val copied = runCatching {
                context.contentResolver.openInputStream(uri)!!.use { input -> target.outputStream().use { input.copyTo(it); it.fd.sync() } }
            }.isSuccess
            if (!copied) { target.delete(); kept++; continue }
            if (move && !deleteOriginal(uri)) kept++
        }
        refresh()
        if (move) kept else 0
    }

    private fun deleteOriginal(uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") File(uri.path!!).delete() else DocumentsContract.deleteDocument(context.contentResolver, uri)
    }.getOrDefault(false)

    fun delete(file: File) {
        if (file.parentFile?.canonicalPath == dir.canonicalPath) file.delete()
        refresh()
    }

    private fun displayName(uri: Uri): String {
        val name = if (uri.scheme == "file") uri.path?.substringAfterLast('/') else runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
        return name?.replace(Regex("[/\\\\:*?\"<>|\\u0000]"), "_")?.trim()?.takeIf { it.isNotEmpty() && it != "." && it != ".." } ?: "file"
    }

    private fun unique(name: String): File {
        var f = File(dir, name)
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        var n = 2
        while (f.exists()) f = File(dir, "$base ($n)$ext").also { n++ }
        return f
    }
}
