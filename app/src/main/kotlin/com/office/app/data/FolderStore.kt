package com.office.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.documentfile.provider.DocumentFile
import com.office.core.FileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

private val Context.folderStore by preferencesDataStore("folders", ReplaceFileCorruptionHandler { emptyPreferences() })

/** One entry in a folder listing. */
data class FolderEntry(
    val uri: Uri,
    val name: String,
    val isDirectory: Boolean,
    val kind: FileKind?,
    val size: Long,
    val modified: Long,
    val canRename: Boolean,
    val canDelete: Boolean,
    val mime: String? = null,
)

/** The name a renamed file gets: an ending that was left out comes back, because it says what the file is. */
fun withEnding(old: String, typed: String): String {
    val ending = old.substringAfterLast('.', "")
    if (ending.isEmpty() || ending.length > 5 || ' ' in ending || typed.substringAfterLast('.', "").equals(ending, ignoreCase = true)) return typed
    return if (FileKind.detect(typed, null) != null) typed else "$typed.$ending"
}

/** Folders the user granted access to (Storage Access Framework trees) and operations on their files. */
class FolderStore(private val context: Context) {
    private val key = stringSetPreferencesKey("trees")

    val folders: Flow<List<Uri>> = context.folderStore.data.map { p -> p[key].orEmpty().map(Uri::parse).sortedBy { it.toString() } }

    suspend fun add(tree: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        context.folderStore.edit { it[key] = it[key].orEmpty() + tree.toString() }
    }

    suspend fun remove(tree: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        context.folderStore.edit { it[key] = it[key].orEmpty() - tree.toString() }
    }

    /** What its provider calls the folder; asking takes a moment. */
    suspend fun displayName(uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull() ?: shortName(uri)
    }

    /** The name as far as the address tells it. */
    fun shortName(uri: Uri): String = uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifEmpty { null } ?: uri.toString()

    /** What is in [folder], read with one question to its provider; fails when the folder cannot be read any more. */
    suspend fun list(folder: Uri): List<FolderEntry> = withContext(Dispatchers.IO) {
        val id = runCatching { DocumentsContract.getDocumentId(folder) }.getOrElse { DocumentsContract.getTreeDocumentId(folder) }
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
        val out = ArrayList<FolderEntry>()
        val cursor = context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(folder, id), columns, null, null)
            ?: throw java.io.FileNotFoundException(folder.toString())
        cursor.use { c ->
            // Providers may answer with other columns than asked for, or in another order.
            val at = columns.map { c.getColumnIndex(it) }
            fun text(i: Int) = if (at[i] < 0 || c.isNull(at[i])) null else c.getString(at[i])
            fun number(i: Int) = if (at[i] < 0 || c.isNull(at[i])) 0L else c.getLong(at[i])
            while (c.moveToNext()) {
                val name = text(1) ?: continue
                if (name.startsWith(".")) continue
                val mime = text(2)
                val directory = mime == Document.MIME_TYPE_DIR
                val flags = number(5).toInt()
                out += FolderEntry(
                    uri = DocumentsContract.buildDocumentUriUsingTree(folder, text(0) ?: continue),
                    name = name,
                    isDirectory = directory,
                    kind = if (directory) null else FileKind.detect(name, mime),
                    size = number(3),
                    modified = number(4),
                    canRename = flags and Document.FLAG_SUPPORTS_RENAME != 0,
                    canDelete = flags and Document.FLAG_SUPPORTS_DELETE != 0,
                    mime = mime,
                )
            }
        }
        val names = java.text.Collator.getInstance()
        out.sortedWith(compareByDescending<FolderEntry> { it.isDirectory }.thenBy(names) { it.name })
    }

    suspend fun createFolder(parent: Uri, name: String): Boolean = withContext(Dispatchers.IO) {
        DocumentFile.fromTreeUri(context, parent)?.createDirectory(name) != null
    }

    /** Renames a document; returns the new URI or null if the provider does not support it. */
    suspend fun rename(uri: Uri, newName: String): Uri? = withContext(Dispatchers.IO) {
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return@withContext null)
            val target = File(file.parentFile, newName)
            if (newName.isBlank() || newName.contains('/') || target.exists() || !file.renameTo(target)) return@withContext null
            onPathsChanged?.invoke(listOf(file.path, target.path))
            return@withContext Uri.fromFile(target)
        }
        val lasting = context.contentResolver.persistedUriPermissions.any { it.uri == uri }
        runCatching { DocumentsContract.renameDocument(context.contentResolver, uri, newName) }.getOrNull()?.also { renamed ->
            // The access to the file under its old address does not count for the new one.
            if (lasting && renamed != uri) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching { context.contentResolver.takePersistableUriPermission(renamed, flags) }
                    .recoverCatching { context.contentResolver.takePersistableUriPermission(renamed, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    suspend fun delete(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return@withContext false)
            return@withContext file.delete().also { if (it) onPathsChanged?.invoke(listOf(file.path)) }
        }
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
    }

    /** Called after files of the phone's storage (file: addresses) were renamed or deleted. */
    var onPathsChanged: ((List<String>) -> Unit)? = null
}
