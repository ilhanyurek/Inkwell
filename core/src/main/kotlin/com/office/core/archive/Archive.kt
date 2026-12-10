package com.office.core.archive

import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** One file or folder in a zip archive; [path] never ends with '/'. */
data class ArchiveEntry(val path: String, val folder: Boolean, val size: Long, val time: Long) {
    val name: String get() = path.substringAfterLast('/')
}

/**
 * Lists and reads zip archives. Names are read as UTF-8 and, when that fails, as the DOS code page older
 * Windows tools use. Folders that only appear in file paths are added, so every level can be browsed.
 */
class Archive private constructor(private val zip: ZipFile) : AutoCloseable {

    val entries: List<ArchiveEntry> = run {
        val files = LinkedHashMap<String, ArchiveEntry>()
        for (e in zip.entries()) {
            val path = clean(e.name) ?: continue
            files[path] = ArchiveEntry(path, e.isDirectory, if (e.isDirectory) 0 else e.size, e.time)
        }
        // Parent folders that have no entry of their own.
        for (path in files.keys.toList()) {
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty() && parent !in files) {
                files[parent] = ArchiveEntry(parent, true, 0, 0)
                parent = parent.substringBeforeLast('/', "")
            }
        }
        files.values.filterNot { isJunk(it.path) }
    }

    /** The folders and files directly inside [folder] ("" is the top), folders first, then by name. */
    fun children(folder: String): List<ArchiveEntry> {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        return entries
            .filter { it.path.startsWith(prefix) && it.path.length > prefix.length && '/' !in it.path.substring(prefix.length) }
            .sortedWith(compareBy<ArchiveEntry> { !it.folder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** Opens a file of the archive; fails for folders, missing entries and encrypted files. */
    fun open(path: String): InputStream {
        val entry = zip.entries().asSequence().firstOrNull { clean(it.name) == path && !it.isDirectory }
            ?: throw java.io.FileNotFoundException(path)
        return zip.getInputStream(entry)
    }

    override fun close() = zip.close()

    companion object {
        fun open(file: File): Archive {
            val zip = try {
                ZipFile(file, Charsets.UTF_8).also { z -> z.entries().asSequence().forEach { it.name } }
            } catch (e: Exception) {
                if (e !is ZipException && e !is IllegalArgumentException) throw e
                ZipFile(file, Charset.forName("IBM437"))
            }
            return Archive(zip)
        }

        /** A safe relative path: no leading slashes, no "." or ".." parts, forward slashes only. */
        internal fun clean(name: String): String? {
            val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
            return parts.joinToString("/").takeIf { it.isNotEmpty() }
        }

        /** Files that macOS adds to archives. */
        private fun isJunk(path: String) = path == "__MACOSX" || path.startsWith("__MACOSX/") || path.endsWith(".DS_Store") || path.substringAfterLast('/').startsWith("._")
    }
}
