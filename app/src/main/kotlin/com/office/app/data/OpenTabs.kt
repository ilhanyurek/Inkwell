package com.office.app.data

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelStore
import com.office.core.FileKind
import org.json.JSONArray
import org.json.JSONObject

/**
 * A file open in a tab. [uri] is the file it was opened with, null for a new, unsaved document; [draftKey] then keeps it
 * apart from other new documents (and names its autosaved draft).
 */
data class Tab(
    val id: String,
    val uri: Uri?,
    val newKind: FileKind? = null,
    val draftKey: String? = null,
    val tool: String? = null,
    /** Where the document was saved since then, when that is another file. */
    val savedAs: Uri? = null,
) {
    /** The file that is on the screen now. */
    val file: Uri? get() = savedAs ?: uri
}

/**
 * The files open in the workspace, the selected one, their titles and which of them have unsaved changes.
 * The list is kept on disk so the same files are offered again after the app was closed.
 */
class OpenTabs(
    context: Context? = null,
    /** Files whose names must not be written down: private ones are not offered again after the app was closed. */
    private val isPrivate: (Uri) -> Boolean = { false },
) {
    private val prefs = context?.applicationContext?.getSharedPreferences("open_tabs", Context.MODE_PRIVATE)

    val tabs = mutableStateListOf<Tab>()
    var selectedId by mutableStateOf<String?>(null)
        private set
    private val dirty = mutableStateMapOf<String, Boolean>()
    private val titles = mutableStateMapOf<String, String>()
    private val kinds = mutableStateMapOf<String, FileKind>()

    /** Each open file keeps its editor's state here, so leaving the editor screen does not lose it. */
    private val stores = HashMap<String, ViewModelStore>()

    /** One file at a time: opening a file closes the others that have no unsaved changes. */
    @Volatile var singleFile = false

    /** A tab whose editor should run its own close flow (it asks about unsaved changes). */
    var pendingClose by mutableStateOf<String?>(null)
    private var counter = 0

    /** The archive that a file was opened out of, until the user has been elsewhere: Back leads there again. */
    private val origins = HashMap<String, String>()

    /** Files read back from disk at start that have not been shown since. */
    private val restored = HashSet<String>()

    init {
        restore()
    }

    val selected: Tab? get() = tabs.firstOrNull { it.id == selectedId } ?: tabs.firstOrNull()

    fun isDirty(id: String) = dirty[id] == true

    fun setDirty(id: String, value: Boolean) {
        if (dirty[id] != value) dirty[id] = value
    }

    fun title(id: String): String? = titles[id]

    fun viewModelStore(id: String): ViewModelStore = stores.getOrPut(id) { ViewModelStore() }

    /**
     * Drops the editors of all open files (the files stay in the list). Called when the app's window is
     * closed for good, so a later start reads every file afresh; unsaved text comes back from its draft.
     */
    fun releaseEditors() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }

    fun setTitle(id: String, title: String) {
        if (titles[id] != title) {
            titles[id] = title
            persist()
        }
    }

    /** What the file turned out to be when it was opened, whatever its name says. */
    fun setKind(id: String, kind: FileKind) {
        if (kinds[id] != kind) kinds[id] = kind
    }

    /** The file type shown on the tab: from the new-document kind, the opened file or its name. */
    fun kindOf(tab: Tab): FileKind = tab.newKind ?: kinds[tab.id] ?: FileKind.detect(titles[tab.id] ?: tab.file?.lastPathSegment, null) ?: FileKind.DOCUMENT

    fun select(id: String) {
        origins.clear()
        if (tabs.any { it.id == id } && selectedId != id) {
            selectedId = id
            persist()
        }
    }

    /** Opens [uri], or selects its tab when it is already open. [from] is the tab of the archive it was taken out of. */
    fun open(uri: Uri, tool: String? = null, from: String? = null) {
        origins.clear()
        val existing = tabs.firstOrNull { it.file == uri }
        if (existing != null) {
            if (tool != null && existing.tool != tool) tabs[tabs.indexOf(existing)] = existing.copy(tool = tool)
            selectedId = existing.id
            if (singleFile) tabs.filter { it.id != existing.id && it.id != from && !isDirty(it.id) }.forEach { close(it.id) }
            persist()
        } else {
            add(Tab(nextId(), uri, tool = tool), from)
        }
        if (from != null) origins[selectedId!!] = from
    }

    /** Back from the file shown to the archive it was opened out of; the file stays open. False when there is none. */
    fun back(): Boolean {
        val from = origins[selectedId]?.takeIf { id -> tabs.any { it.id == id } } ?: return false
        select(from)
        return true
    }

    /** The editor has taken up the tool its file was opened for. The next time the file is shown without it. */
    fun toolTaken(id: String) {
        val i = tabs.indexOfFirst { it.id == id }
        if (i >= 0 && tabs[i].tool != null) tabs[i] = tabs[i].copy(tool = null)
    }

    fun openNew(kind: FileKind) {
        add(Tab(nextId(), null, newKind = kind, draftKey = DraftStore.newKey()))
    }

    /** A recovered draft: of an existing file (opens the file) or of a new document. */
    fun openDraft(key: String, uri: Uri?, kind: FileKind) {
        if (uri != null) return open(uri)
        tabs.firstOrNull { it.draftKey == key }?.let { selectedId = it.id; persist(); return }
        add(Tab(nextId(), null, newKind = kind, draftKey = key))
    }

    /** The document in the tab was saved as [uri]: the tab stands for that file now, and its editor goes on. */
    fun setFile(id: String, uri: Uri) {
        val i = tabs.indexOfFirst { it.id == id }
        if (i < 0 || tabs[i].file == uri) return
        tabs[i] = tabs[i].copy(savedAs = uri.takeIf { it != tabs[i].uri })
        persist()
    }

    private fun add(tab: Tab, from: String? = null) {
        if (singleFile) tabs.filter { it.id != from && !isDirty(it.id) }.forEach { close(it.id) }
        val at = tabs.indexOfFirst { it.id == selectedId }.let { if (it < 0) tabs.size else it + 1 }
        tabs.add(at, tab)
        selectedId = tab.id
        persist()
    }

    /** Closes [id] and selects its neighbour, or the archive it came from. Returns true when no tab is left. */
    fun close(id: String): Boolean {
        val i = tabs.indexOfFirst { it.id == id }
        if (i < 0) return tabs.isEmpty()
        tabs.removeAt(i)
        dirty.remove(id)
        titles.remove(id)
        kinds.remove(id)
        stores.remove(id)?.clear()
        if (pendingClose == id) pendingClose = null
        val from = origins.remove(id)
        if (selectedId == id) selectedId = tabs.firstOrNull { it.id == from }?.id ?: tabs.getOrNull(i.coerceAtMost(tabs.lastIndex))?.id
        persist()
        return tabs.isEmpty()
    }

    /**
     * Asks to close [id]: a tab without unsaved changes closes at once; otherwise it is shown and its editor
     * asks whether to save. Returns true when no tab is left.
     */
    fun requestClose(id: String): Boolean {
        if (!isDirty(id)) return close(id)
        select(id)
        pendingClose = id
        return false
    }

    /**
     * With one file at a time, the files left open last time are not offered again: closes the ones read back
     * at start whose editor has not been shown. Their unsaved text is kept as a draft, which Home lists.
     */
    fun dropRestored() {
        tabs.filter { it.id in restored && it.id !in stores }.forEach { close(it.id) }
        restored.clear()
    }

    /** Closes the tabs of files that are gone, unless their editor is loaded and still holds the content. */
    fun closeGone(uris: Set<Uri>) {
        tabs.filter { it.file in uris && it.id !in stores && !isDirty(it.id) }.forEach { close(it.id) }
    }

    /**
     * A file was renamed or moved: its tab goes on with the new address, and reads the file again. False when the file is
     * open with unsaved changes, which would be saved under the old address.
     */
    fun canMove(uri: Uri): Boolean = tabs.none { it.file == uri && isDirty(it.id) }

    fun moved(old: Uri, new: Uri, name: String) {
        val i = tabs.indexOfFirst { it.file == old }
        if (i < 0) return
        stores.remove(tabs[i].id)?.clear()
        tabs[i] = Tab(tabs[i].id, new)
        titles[tabs[i].id] = name
        persist()
    }

    /** Closes the tab of a file the user deleted. */
    fun deleted(uri: Uri) {
        tabs.firstOrNull { it.file == uri }?.let { close(it.id) }
    }

    /** Closes every tab without unsaved changes. Returns true when no tab is left. */
    fun closeSaved(): Boolean {
        tabs.filter { !isDirty(it.id) }.forEach { close(it.id) }
        return tabs.isEmpty()
    }

    private fun nextId() = "t${++counter}"

    private fun persist() {
        val p = prefs ?: return
        val arr = JSONArray()
        for (t in tabs) {
            val file = t.file
            if (file != null && isPrivate(file)) continue
            // Files opened for a one-off tool are not reopened with that tool.
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    if (file != null) put("uri", file.toString())
                    else {
                        t.newKind?.let { put("kind", it.name) }
                        t.draftKey?.let { put("draft", it) }
                    }
                    titles[t.id]?.let { put("title", it) }
                },
            )
        }
        p.edit().putString("tabs", arr.toString()).putString("selected", selectedId).putInt("counter", counter).apply()
    }

    private fun restore() {
        val p = prefs ?: return
        runCatching {
            counter = p.getInt("counter", 0)
            val arr = JSONArray(p.getString("tabs", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getString("id")
                val uri = o.optString("uri").takeIf { it.isNotEmpty() }?.let(Uri::parse)
                val kind = o.optString("kind").takeIf { it.isNotEmpty() }?.let { runCatching { FileKind.valueOf(it) }.getOrNull() }
                if (uri == null && kind == null) continue
                tabs += Tab(id, uri, newKind = kind, draftKey = o.optString("draft").takeIf { it.isNotEmpty() })
                restored += id
                o.optString("title").takeIf { it.isNotEmpty() }?.let { titles[id] = it }
                id.removePrefix("t").toIntOrNull()?.let { if (it > counter) counter = it }
            }
            selectedId = p.getString("selected", null)?.takeIf { s -> tabs.any { it.id == s } } ?: tabs.firstOrNull()?.id
        }.onFailure { tabs.clear(); titles.clear() }
    }
}
