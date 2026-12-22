package com.office.app.data

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Copies of files that another app shared only for a short time (from a chat or an e-mail, say). Android ends
 * that access when Inkwell closes, so the copy is what the recent list opens afterwards. A copy lives as long
 * as its entry in the list and is left out of backups.
 */
class OpenedCopies(context: Context) {

    class Copy(val file: File, val name: String, val mime: String?)

    private val dir = File(context.noBackupFilesDir, "opened")

    private fun file(uri: Uri) = File(dir, DraftStore.keyFor(uri) + ".bin")
    private fun meta(uri: Uri) = File(dir, DraftStore.keyFor(uri) + ".json")

    fun get(uri: Uri): Copy? = runCatching {
        val f = file(uri).takeIf { it.isFile } ?: return null
        val o = JSONObject(meta(uri).readText())
        Copy(f, o.getString("name"), o.optString("mime").takeIf { it.isNotEmpty() })
    }.getOrNull()

    /** Keeps what [open] reads; a file over [MAX_FILE] is not kept. An older copy stays until the new one is complete. */
    @Synchronized
    fun keep(uri: Uri, name: String, mime: String?, open: () -> InputStream?) {
        dir.mkdirs()
        val tmp = File(dir, DraftStore.keyFor(uri) + ".tmp")
        val complete = runCatching {
            open()!!.use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE) return@runCatching false
                        out.write(buffer, 0, n)
                    }
                }
            }
            true
        }.getOrDefault(false)
        if (!complete) { tmp.delete(); return }
        meta(uri).writeText(JSONObject().put("name", name).put("mime", mime.orEmpty()).toString())
        val target = file(uri)
        target.delete()
        if (!tmp.renameTo(target)) tmp.delete()
        trim()
    }

    /** The user saved the file: its copy gets the same [content]. Without room for that, no copy is better than an old one. */
    @Synchronized
    fun update(uri: Uri, content: (OutputStream) -> Unit) {
        val target = file(uri).takeIf { it.isFile } ?: return
        val tmp = File(dir, DraftStore.keyFor(uri) + ".tmp")
        val complete = runCatching { tmp.outputStream().use(content); tmp.length() <= MAX_FILE }.getOrDefault(false)
        target.delete()
        if (!complete || !tmp.renameTo(target)) { tmp.delete(); remove(uri) }
    }

    @Synchronized
    fun remove(uri: Uri) {
        file(uri).delete()
        meta(uri).delete()
    }

    /** Deletes the copies of files that are not among [uris]. */
    @Synchronized
    fun retain(uris: Collection<Uri>) {
        val keys = uris.mapTo(HashSet()) { DraftStore.keyFor(it) }
        dir.listFiles().orEmpty().forEach { if (it.nameWithoutExtension !in keys) it.delete() }
    }

    /** Lets the oldest copies go once all of them together are over [MAX_TOTAL]. */
    private fun trim() {
        var total = 0L
        dir.listFiles { f -> f.extension == "bin" }.orEmpty().sortedByDescending { it.lastModified() }.forEach { f ->
            total += f.length()
            if (total > MAX_TOTAL) { f.delete(); File(dir, f.nameWithoutExtension + ".json").delete() }
        }
    }

    private companion object {
        const val MAX_FILE = 50L * 1024 * 1024
        const val MAX_TOTAL = 300L * 1024 * 1024
    }
}
