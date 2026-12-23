package com.office.core.zip

import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** An in-memory view of an OPC (Office Open XML) zip package. */
class ZipPackage(val entries: Map<String, ByteArray>) {

    /** Part names do not depend on capitals, but some programs write them one way and refer to them another way. */
    private val folded: Map<String, String> by lazy { entries.keys.associateBy { it.lowercase() } }

    private fun find(path: String): String? {
        val p = path.removePrefix("/")
        return if (entries.containsKey(p)) p else folded[p.lowercase()] ?: if ('%' in p) folded[decoded(p).lowercase()] else null
    }

    private fun decoded(p: String) = runCatching { java.net.URLDecoder.decode(p.replace("+", "%2B"), "UTF-8") }.getOrDefault(p)

    operator fun contains(path: String) = find(path) != null

    fun bytes(path: String): ByteArray? = find(path)?.let { entries[it] }

    /** The name under which [path] is in the package, which may be written with other capitals. */
    fun nameOf(path: String): String? = find(path)

    /** The part [path] for reading; of a package on the phone only as much is read as is needed. */
    fun stream(path: String): InputStream? = find(path)?.let { name -> (entries as? ZipOnDisk)?.open(name) ?: entries[name]?.inputStream() }

    fun xml(path: String): XmlElement? = bytes(path)?.let { XmlParser.parse(it) }

    /**
     * Reads the relationships of [partPath] (e.g. `word/document.xml` →
     * `word/_rels/document.xml.rels`) as id → absolute target path.
     */
    fun relationships(partPath: String): Map<String, Relationship> {
        val dir = partPath.substringBeforeLast('/', "")
        val file = partPath.substringAfterLast('/')
        val relsPath = if (dir.isEmpty()) "_rels/$file.rels" else "$dir/_rels/$file.rels"
        val root = xml(relsPath) ?: return emptyMap()
        return root.children("Relationship").mapNotNull { r ->
            val id = r.attr("Id") ?: return@mapNotNull null
            val target = r.attr("Target") ?: return@mapNotNull null
            val external = r.attr("TargetMode") == "External"
            id to Relationship(
                id = id,
                type = r.attr("Type").orEmpty(),
                target = if (external) target else resolve(dir, target).let { find(it) ?: it },
                external = external,
            )
        }.toMap()
    }

    data class Relationship(val id: String, val type: String, val target: String, val external: Boolean)

    companion object {
        /** Guards against zip bombs: refuse packages that inflate beyond this. */
        const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

        fun read(input: InputStream): ZipPackage = read(input.use { it.readBytes() })

        fun read(bytes: ByteArray): ZipPackage {
            val map = runCatching { directory(bytes) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: stream(bytes)
            if (map.isEmpty()) throw IllegalArgumentException("Not a zip package or empty")
            return ZipPackage(map)
        }

        private fun name(raw: String) = raw.replace('\\', '/').removePrefix("/")

        /** Reads the entries one after another, for files whose list at the end is missing or damaged. */
        private fun stream(bytes: ByteArray): Map<String, ByteArray> {
            val map = LinkedHashMap<String, ByteArray>()
            var total = 0L
            ZipInputStream(bytes.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val data = zip.readBytes()
                        total += data.size
                        if (total > MAX_TOTAL_BYTES) throw IllegalStateException("Package too large")
                        map[name(entry.name)] = data
                    }
                    zip.closeEntry()
                }
            }
            return map
        }

        /** Reads the entries that the list at the end of the file names; it alone knows the size of every entry. */
        private fun directory(b: ByteArray): Map<String, ByteArray>? {
            fun u16(at: Int) = (b[at].toInt() and 0xFF) or (b[at + 1].toInt() and 0xFF shl 8)
            fun u32(at: Int) = (u16(at).toLong() or (u16(at + 2).toLong() shl 16))
            var end = b.size - 22
            while (end >= 0 && end > b.size - 22 - 65_536 && u32(end) != 0x06054b50L) end--
            if (end < 0 || u32(end) != 0x06054b50L) return null
            val count = u16(end + 10)
            var at = u32(end + 16)
            if (count == 0xFFFF || at == 0xFFFFFFFFL) return null
            val map = LinkedHashMap<String, ByteArray>()
            var total = 0L
            repeat(count) {
                val p = at.toInt()
                if (u32(p) != 0x02014b50L) return null
                val flags = u16(p + 8)
                val method = u16(p + 10)
                val packed = u32(p + 20)
                val size = u32(p + 24)
                val nameLength = u16(p + 28)
                val local = u32(p + 42)
                if (packed == 0xFFFFFFFFL || size == 0xFFFFFFFFL || local == 0xFFFFFFFFL || flags and 1 != 0) return null
                val entry = name(String(b, p + 46, nameLength, Charsets.UTF_8))
                at += 46 + nameLength + u16(p + 30) + u16(p + 32)
                if (entry.endsWith("/")) return@repeat
                total += size
                if (total > MAX_TOTAL_BYTES) throw IllegalStateException("Package too large")
                val l = local.toInt()
                if (u32(l) != 0x04034b50L) return null
                val data = l + 30 + u16(l + 26) + u16(l + 28)
                map[entry] = when (method) {
                    0 -> b.copyOfRange(data, data + packed.toInt())
                    8 -> inflate(b, data, packed.toInt(), size.toInt()) ?: return null
                    else -> return null
                }
            }
            return map
        }

        private fun inflate(b: ByteArray, from: Int, length: Int, size: Int): ByteArray? {
            val out = ByteArray(size)
            val inflater = Inflater(true)
            try {
                inflater.setInput(b, from, length)
                var n = 0
                while (n < size) {
                    val k = inflater.inflate(out, n, size - n)
                    if (k == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break
                    n += k
                }
                return if (n == size) out else null
            } finally {
                inflater.end()
            }
        }

        /** Resolves an OPC relative target against the directory of the source part. */
        fun resolve(baseDir: String, target: String): String {
            if (target.startsWith("/")) return target.removePrefix("/")
            val parts = ArrayList<String>()
            if (baseDir.isNotEmpty()) parts += baseDir.split('/')
            for (seg in target.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts += seg
                }
            }
            return parts.joinToString("/")
        }

        /** OpenDocument requires "mimetype" first and uncompressed; it is written that way when present. */
        fun write(output: OutputStream, entries: List<Pair<String, ByteArray>>) =
            write(output, entries.sortedBy { if (it.first == "mimetype") 0 else 1 }.asSequence())

        /** Writes [entries] one after the other, so that large ones need not all be in memory at once. */
        fun write(output: OutputStream, entries: Sequence<Pair<String, ByteArray>>) {
            val zip = ZipOutputStream(output)
            for ((name, data) in entries) {
                val entry = ZipEntry(name)
                if (name == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.compressedSize = data.size.toLong()
                    entry.crc = java.util.zip.CRC32().also { it.update(data) }.value
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
            zip.finish()
            zip.flush()
        }
    }
}
