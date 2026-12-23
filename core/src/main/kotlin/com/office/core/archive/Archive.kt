package com.office.core.archive

import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/** One file or folder in a zip archive; [path] never ends with '/'. [locked] files need a password. */
data class ArchiveEntry(val path: String, val folder: Boolean, val size: Long, val time: Long, val locked: Boolean = false) {
    val name: String get() = path.substringAfterLast('/')
}

/** Lists and reads zip archives. Folders that only appear in file paths are added, so every level can be browsed. */
class Archive private constructor(private val zip: ZipReader) {

    private val files = LinkedHashMap<String, ZipReader.Entry>()

    val entries: List<ArchiveEntry> = run {
        val found = LinkedHashMap<String, ArchiveEntry>()
        for (e in zip.entries) {
            val path = clean(e.name) ?: continue
            found[path] = ArchiveEntry(path, e.folder, if (e.folder) 0 else e.size, e.time, !e.folder && e.locked)
            if (!e.folder) files[path] = e
        }
        // Parent folders that have no entry of their own.
        for (path in found.keys.toList()) {
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty() && parent !in found) {
                found[parent] = ArchiveEntry(parent, true, 0, 0)
                parent = parent.substringBeforeLast('/', "")
            }
        }
        found.values.filterNot { isJunk(it.path) }
    }

    private val byFolder: Map<String, List<ArchiveEntry>> by lazy { entries.groupBy { it.path.substringBeforeLast('/', "") } }

    /** The folders and files directly inside [folder] ("" is the top), folders first, then by name. */
    fun children(folder: String): List<ArchiveEntry> = byFolder[folder].orEmpty()
        .sortedWith(compareBy<ArchiveEntry> { !it.folder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /**
     * Opens a file of the archive. Throws [ZipPasswordException] when it needs a [password] or another one; a wrong one
     * can also come out only while reading.
     */
    fun open(path: String, password: String? = null): InputStream = zip.open(files[path] ?: throw FileNotFoundException(path), password)

    /** Whether [password] opens the file: it is unpacked as a whole to be sure, unless it is large. */
    fun accepts(path: String, password: String): Boolean = try {
        open(path, password).use { input ->
            val buffer = ByteArray(16 * 1024)
            var left = 8 * 1024 * 1024
            while (left > 0) left -= input.read(buffer).also { if (it < 0) return true }
        }
        true
    } catch (e: ZipPasswordException) {
        false
    }

    companion object {
        /** [language] is that of the reader: the names in old archives are most likely written in it. */
        fun open(file: File, language: String = "en") = Archive(ZipReader(file, language))

        /** A safe relative path: no leading slashes, no "." or ".." parts, forward slashes only. */
        internal fun clean(name: String): String? {
            val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
            return parts.joinToString("/").takeIf { it.isNotEmpty() }
        }

        /** Files that macOS adds to archives. */
        private fun isJunk(path: String) = path == "__MACOSX" || path.startsWith("__MACOSX/") || path.endsWith(".DS_Store") || path.substringAfterLast('/').startsWith("._")
    }
}
