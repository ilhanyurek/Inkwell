package com.office.app.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.office.core.FileKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

data class RecentFile(
    val uri: Uri,
    val name: String,
    val kind: FileKind,
    val size: Long?,
    val lastOpened: Long,
    val pinned: Boolean = false,
    /** When it was last saved here; 0 when it never was. */
    val saved: Long = 0,
)

private val Context.recentsStore by preferencesDataStore("recents", ReplaceFileCorruptionHandler { emptyPreferences() })

class RecentFilesStore(private val context: Context) {

    private val key = stringPreferencesKey("files")

    val files: Flow<List<RecentFile>> = context.recentsStore.data.map { prefs -> decode(prefs[key]) }

    suspend fun record(info: FileInfo) {
        val kind = info.kind ?: return
        // Private files stay out of the list.
        if (PrivateFiles.isPrivate(context, info.uri)) return
        update { list ->
            val existing = list.firstOrNull { it.uri == info.uri }
            val entry = RecentFile(info.uri, info.name, kind, info.size, System.currentTimeMillis(), existing?.pinned ?: false, existing?.saved ?: 0)
            limited(listOf(entry) + list.filter { it.uri != info.uri })
        }
    }

    /** Pinned files stay however many others are opened after them. */
    private fun limited(list: List<RecentFile>): List<RecentFile> {
        var others = 0
        return list.filter { it.pinned || others++ < MAX }
    }

    /** The user saved the file: its entry shows the new size, and its picture is drawn again. */
    suspend fun written(uri: Uri, size: Long) = update { list ->
        list.map { if (it.uri == uri) it.copy(size = size, saved = System.currentTimeMillis()) else it }
    }

    suspend fun setPinned(uri: Uri, pinned: Boolean) = update { list ->
        list.map { if (it.uri == uri) it.copy(pinned = pinned) else it }
    }

    /** Pins or unpins [file]; a file found on the phone that was never opened is added to the list. */
    suspend fun setPinned(file: RecentFile, pinned: Boolean) = update { list ->
        if (list.any { it.uri == file.uri }) list.map { if (it.uri == file.uri) it.copy(pinned = pinned) else it }
        else limited(listOf(file.copy(pinned = pinned)) + list)
    }

    suspend fun remove(uri: Uri) = update { list -> list.filter { it.uri != uri } }

    /** After a rename: the entry of [old], if there is one, now points at the renamed file, and not one of a file that had its name before. */
    suspend fun replace(old: Uri, info: FileInfo) = update { list ->
        if (list.none { it.uri == old }) list
        else list.filter { it.uri == old || it.uri != info.uri }.map { if (it.uri == old) it.copy(uri = info.uri, name = info.name, kind = info.kind ?: it.kind, size = info.size) else it }
    }

    suspend fun clear() = update { list -> list.filter { it.pinned } }

    /** Called for every file that left the list. */
    var onRemoved: ((Uri) -> Unit)? = null

    private suspend fun update(transform: (List<RecentFile>) -> List<RecentFile>) {
        var gone = emptySet<Uri>()
        context.recentsStore.edit { prefs ->
            val old = decode(prefs[key])
            val new = transform(old)
            gone = old.mapTo(HashSet()) { it.uri } - new.mapTo(HashSet()) { it.uri }
            prefs[key] = encode(new)
        }
        gone.forEach { onRemoved?.invoke(it) }
    }

    private fun encode(list: List<RecentFile>): String = JSONArray().apply {
        list.forEach { f ->
            put(
                JSONObject()
                    .put("uri", f.uri.toString())
                    .put("name", f.name)
                    .put("kind", f.kind.name)
                    .put("size", f.size ?: -1L)
                    .put("time", f.lastOpened)
                    .put("pinned", f.pinned)
                    .put("saved", f.saved),
            )
        }
    }.toString()

    private fun decode(json: String?): List<RecentFile> {
        if (json.isNullOrEmpty()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val kind = runCatching { FileKind.valueOf(o.getString("kind")) }.getOrNull() ?: return@mapNotNull null
                RecentFile(
                    uri = Uri.parse(o.getString("uri")),
                    name = o.getString("name"),
                    kind = kind,
                    size = o.optLong("size", -1L).takeIf { it >= 0 },
                    lastOpened = o.optLong("time"),
                    pinned = o.optBoolean("pinned"),
                    saved = o.optLong("saved"),
                )
            }.distinctBy { it.uri }
        }.getOrDefault(emptyList())
    }

    private companion object {
        const val MAX = 60
    }
}
