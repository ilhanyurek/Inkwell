package com.office.app.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.office.core.FileKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** A document found in the phone's shared storage. */
data class DeviceDocument(val path: String, val kind: FileKind, val size: Long, val modified: Long) {
    val name: String get() = path.substringAfterLast('/')
    val uri: Uri get() = Uri.fromFile(File(path))
}

/**
 * "Find all documents": lists the documents in the phone's shared storage from Android's media index.
 * It is off until the user allows it: Android 11 and later call this All files access, older versions
 * storage access. Without it nothing is read and the list stays empty.
 */
class DeviceDocuments(private val context: Context, private val scope: CoroutineScope) {

    private val _access = MutableStateFlow(hasAccess())
    /** Whether Inkwell may list the documents on the phone. */
    val access: StateFlow<Boolean> = _access

    private val _documents = MutableStateFlow<List<DeviceDocument>?>(null)
    /** The documents found, newest first; null until the first search has finished or without access. */
    val documents: StateFlow<List<DeviceDocument>?> = _documents

    private val mutex = Mutex()
    private var observer: ContentObserver? = null
    private var pending: Job? = null
    private var lastSearch = 0L
    private var preview = false

    fun hasAccess(): Boolean = allowed(context)

    /**
     * Checks the access again (the user may have changed it in Android's settings) and searches when it is
     * on. A search that finished less than [minAgeMs] ago is kept.
     */
    suspend fun refresh(minAgeMs: Long = 0) {
        if (preview) return
        val allowed = hasAccess()
        _access.value = allowed
        if (!allowed) {
            _documents.value = null
            stopWatching()
            return
        }
        if (_documents.value != null && System.currentTimeMillis() - lastSearch < minAgeMs) return
        mutex.withLock {
            val found = withContext(Dispatchers.IO) { runCatching { search() }.getOrNull() }
            if (found != null) {
                _documents.value = found
                lastSearch = System.currentTimeMillis()
            }
        }
        startWatching()
    }

    /** The system page where the user turns the access on or off. */
    fun settingsIntent(): Intent = if (Build.VERSION.SDK_INT >= 30) {
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }

    /** Fallback when a phone has no per-app page for All files access. */
    fun generalSettingsIntent(): Intent = if (Build.VERSION.SDK_INT >= 30) {
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }

    /** Tells the media index about a changed, renamed or deleted file so the list stays right. */
    fun notifyChanged(vararg paths: String) {
        runCatching { MediaScannerConnection.scanFile(context, paths, null, null) }
        scheduleRefresh()
    }

    /** Shows the given list without searching (screen previews and tests). */
    fun showForPreview(docs: List<DeviceDocument>?) {
        preview = true
        _access.value = docs != null
        _documents.value = docs
    }

    private fun search(): List<DeviceDocument> {
        val collection = MediaStore.Files.getContentUri("external")
        val data = MediaStore.Files.FileColumns.DATA
        val projection = arrayOf(data, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.MIME_TYPE)
        // LIKE ignores case for these ASCII endings; hidden folders and files (a part starting with ".") are left out.
        val selection = SEARCHED_EXTENSIONS.joinToString(" OR ", prefix = "(", postfix = ")") { "$data LIKE ?" } + " AND $data NOT LIKE ?"
        val args = SEARCHED_EXTENSIONS.map { "%.$it" } + "%/.%"
        val out = ArrayList<DeviceDocument>()
        context.contentResolver.query(collection, projection, selection, args.toTypedArray(), null)?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(0) ?: continue
                val file = File(path)
                if (!file.isFile) continue
                val kind = FileKind.detect(file.name, c.getString(3)) ?: continue
                val size = c.getLong(1).takeIf { it > 0 } ?: file.length()
                val modified = c.getLong(2).takeIf { it > 0 }?.times(1000) ?: file.lastModified()
                out += DeviceDocument(path, kind, size, modified)
            }
        }
        return out.distinctBy { it.path }.sortedByDescending { it.modified }
    }

    private fun startWatching() {
        if (observer != null) return
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = scheduleRefresh()
        }
        runCatching { context.contentResolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, o) }
            .onSuccess { observer = o }
    }

    private fun stopWatching() {
        observer?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
        observer = null
    }

    /** Whether the app is on the screen. While it is not, nothing is searched for; the list is made anew when it is shown again. */
    @Volatile var visible = true

    /** New downloads and changes come in bursts; search once they settle. */
    private fun scheduleRefresh() {
        lastSearch = 0
        pending?.cancel()
        if (!visible) return
        pending = scope.launch {
            delay(1500)
            refresh()
        }
    }

    companion object {
        /** Kinds of text files that are settings or logs rather than documents. */
        private val NOT_DOCUMENTS = setOf("log", "ini", "json", "xml", "yaml", "yml", "zip", "conf", "cfg", "properties", "srt", "tab", "dot", "pot")

        val SEARCHED_EXTENSIONS: List<String> = FileKind.entries.flatMap { it.extensions }.filter { it !in NOT_DOCUMENTS }.distinct()

        fun allowed(context: Context): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                Environment.isExternalStorageManager()
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
        }.getOrDefault(false)

        /** The file system path of a document of the phone's own storage, to match it with the list. */
        fun pathOf(context: Context, uri: Uri): String? = runCatching {
            if (uri.scheme == "file") return uri.path
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val id = DocumentsContract.getDocumentId(uri)
                    val volume = id.substringBefore(':')
                    val rest = id.substringAfter(':', "")
                    val root = if (volume == "primary") Environment.getExternalStorageDirectory().path else "/storage/$volume"
                    "$root/$rest"
                }
                // "raw:/storage/…", or "msf:12" and "document:12" for number 12 of the media index.
                "com.android.providers.downloads.documents", "com.android.providers.media.documents" -> {
                    val id = DocumentsContract.getDocumentId(uri)
                    if (id.startsWith("raw:")) id.removePrefix("raw:") else id.substringAfter(':', "").toLongOrNull()?.let { indexed(context, it) }
                }
                "media" -> uri.lastPathSegment?.toLongOrNull()?.let { indexed(context, it) }
                else -> null
            }
        }.getOrNull()

        /** Where file number [id] of Android's media index is; only known with the access to all files. */
        private fun indexed(context: Context, id: Long): String? {
            if (!allowed(context)) return null
            val file = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
            return context.contentResolver.query(file, arrayOf(MediaStore.Files.FileColumns.DATA), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }
    }
}
