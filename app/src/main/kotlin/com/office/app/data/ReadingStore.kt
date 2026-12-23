package com.office.app.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where the reader was in each PDF or book and the pages they bookmarked. Kept on the phone only, for the files
 * opened most recently.
 */
class ReadingStore(context: Context) {

    data class Place(val page: Int, val bookmarks: List<Int>)

    private val prefs = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
    private val settings = context.getSharedPreferences("reading_settings", Context.MODE_PRIVATE)

    /** How pages are coloured: "NORMAL", "NIGHT" or "SEPIA". */
    var pageColor: String
        get() = settings.getString("page_color", null) ?: "NORMAL"
        set(value) = settings.edit().putString("page_color", value).apply()

    /** Read-aloud speed, 1 being the engine's normal pace. */
    var readingRate: Float
        get() = settings.getFloat("rate", 1f)
        set(value) = settings.edit().putFloat("rate", value).apply()

    /** Text size in the e-book reader, 1 being the normal size. */
    var bookTextScale: Float
        get() = settings.getFloat("book_text", 1f)
        set(value) = settings.edit().putFloat("book_text", value).apply()

    fun get(uri: Uri): Place {
        val o = prefs.getString(uri.toString(), null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Place(0, emptyList())
        val marks = o.optJSONArray("b")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()
        return Place(o.optInt("p", 0).coerceAtLeast(0), marks.filter { it >= 0 }.distinct().sorted())
    }

    fun setPage(uri: Uri, page: Int) = put(uri, get(uri).copy(page = page))

    fun setBookmarks(uri: Uri, pages: List<Int>) = put(uri, get(uri).copy(bookmarks = pages.distinct().sorted()))

    /** A copy of [from] was saved as [to]: reading goes on where it was. */
    fun copy(from: Uri, to: Uri) = put(to, get(from))

    fun forget(uri: Uri) = prefs.edit().remove(uri.toString()).apply()

    /** The file was renamed: its page and its bookmarks belong to the new address. */
    fun move(from: Uri, to: Uri) {
        if (!prefs.contains(from.toString()) || from == to) return
        copy(from, to)
        prefs.edit().remove(from.toString()).apply()
    }

    private fun put(uri: Uri, place: Place) {
        val o = JSONObject()
            .put("p", place.page)
            .put("b", JSONArray(place.bookmarks))
            .put("t", System.currentTimeMillis())
        val edit = prefs.edit().putString(uri.toString(), o.toString())
        // Forget the files read longest ago.
        val all = prefs.all
        if (all.size > MAX) {
            all.entries
                .sortedBy { (it.value as? String)?.let { v -> runCatching { JSONObject(v).optLong("t") }.getOrNull() } ?: 0L }
                .take(all.size - MAX)
                .forEach { if (it.key != uri.toString()) edit.remove(it.key) }
        }
        edit.apply()
    }

    private companion object {
        const val MAX = 300
    }
}
