package com.office.core.zip

import com.office.core.archive.ZipReader
import java.io.File
import java.io.InputStream

/**
 * The entries of a zip file on the phone, read when they are asked for. A book with hundreds of pictures need not be in
 * memory as a whole this way.
 */
class ZipOnDisk(file: File) : AbstractMap<String, ByteArray>() {

    private val zip = ZipReader(file, "en")
    private val names = LinkedHashMap<String, ZipReader.Entry>()

    init {
        for (e in zip.entries) if (!e.folder) names[e.name.replace('\\', '/').removePrefix("/")] = e
    }

    override val size: Int get() = names.size
    override val keys: Set<String> get() = names.keys
    override fun containsKey(key: String) = names.containsKey(key)

    /** Null also when the entry cannot be read any more. */
    override fun get(key: String): ByteArray? = runCatching { open(key)?.use { it.readBytes() } }.getOrNull()

    override val entries: Set<Map.Entry<String, ByteArray>> by lazy {
        names.keys.mapTo(LinkedHashSet()) { name ->
            object : Map.Entry<String, ByteArray> {
                override val key = name
                override val value: ByteArray get() = get(name) ?: ByteArray(0)
            }
        }
    }

    fun open(name: String): InputStream? = names[name]?.let { zip.open(it, check = false) }
}
