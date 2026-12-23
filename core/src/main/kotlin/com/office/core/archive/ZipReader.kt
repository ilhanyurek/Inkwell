package com.office.core.archive

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The file is packed in a way that is not known here. */
class UnknownPackingException(method: Int) : IOException("Unknown packing method $method")

/** The file in the archive needs a password, or another one than was given. */
class ZipPasswordException : IOException("Password needed")

/**
 * Reads zip files by the list at their end. Java's own reader refuses a whole archive because of a single file with a
 * password, a name in an old code page or, on newer phones, a name with "..".
 */
internal class ZipReader(private val file: File, language: String) {

    class Entry(
        val name: String,
        val method: Int,
        val flags: Int,
        val crc: Long,
        val packed: Long,
        val size: Long,
        val offset: Long,
        /** Milliseconds, in the phone's time zone. */
        val time: Long,
        private val dosTime: Int,
        /** Key length of WinZip's encryption in bytes, or 0; [method] is then the packing inside it. */
        val aes: Int,
        /** The older kind of WinZip's encryption keeps the checksum, the newer one leaves it out. */
        val checked: Boolean,
    ) {
        val folder get() = name.endsWith('/') || name.endsWith('\\')
        val locked get() = flags and 1 != 0

        /** The byte that tells a right password from a wrong one. */
        val check get() = if (flags and 8 != 0) (dosTime shr 8) and 0xFF else (crc shr 24).toInt() and 0xFF
    }

    /** Bytes in front of the archive, as in archives that unpack themselves. */
    private var shift = 0L
    val entries: List<Entry>

    init {
        RandomAccessFile(file, "r").use { f ->
            val tail = ByteArray(minOf(f.length(), 22L + 65_535).toInt())
            val tailAt = f.length() - tail.size
            f.seek(tailAt)
            f.readFully(tail)
            var e = tail.size - 22
            while (e >= 0 && u32(tail, e) != 0x06054b50L) e--
            if (e < 0) throw IOException("Not a zip archive")
            var size = u32(tail, e + 12)
            var start = u32(tail, e + 16)
            var end = tailAt + e
            // Archives with files of more than 4 GB, or more than 65535 files, have a second, larger end record.
            if (e >= 20 && u32(tail, e - 20) == 0x07064b50L) {
                val at = u64(tail, e - 20 + 8)
                val big = ByteArray(56)
                for (p in listOf(at, end - 20 - 56)) {
                    if (p < 0 || p + 56 > f.length()) continue
                    f.seek(p)
                    f.readFully(big)
                    if (u32(big, 0) != 0x06064b50L) continue
                    size = u64(big, 40)
                    start = u64(big, 48)
                    end = p
                    break
                }
            }
            shift = end - size - start
            if (size < 0 || size > 512L * 1024 * 1024 || end - size < 0) throw IOException("Damaged zip archive")
            val list = ByteArray(size.toInt())
            f.seek(end - size)
            f.readFully(list)
            entries = read(list, language)
        }
    }

    private fun read(b: ByteArray, language: String): List<Entry> {
        val starts = ArrayList<Int>()
        var at = 0
        while (at + 46 <= b.size && u32(b, at) == 0x02014b50L) {
            starts += at
            at += 46 + u16(b, at + 28) + u16(b, at + 30) + u16(b, at + 32)
        }
        val raw = starts.filter { u16(b, it + 8) and 0x800 == 0 }.map { b.copyOfRange(it + 46, minOf(it + 46 + u16(b, it + 28), b.size)) }
        val charset = listOf(Charsets.UTF_8, oldCharset(language)).firstOrNull { c -> raw.all { decode(it, c) != null } } ?: Charset.forName("IBM437")
        return starts.map { p ->
            val flags = u16(b, p + 8)
            val nameLength = u16(b, p + 28)
            val bytes = b.copyOfRange(p + 46, minOf(p + 46 + nameLength, b.size))
            var method = u16(b, p + 10)
            var packed = u32(b, p + 20)
            var size = u32(b, p + 24)
            var offset = u32(b, p + 42)
            var aes = 0
            var checked = true
            var name: String? = if (flags and 0x800 != 0) String(bytes, Charsets.UTF_8) else null
            var x = p + 46 + nameLength
            val end = minOf(x + u16(b, p + 30), b.size)
            while (x + 4 <= end) {
                val id = u16(b, x)
                val length = u16(b, x + 2)
                var d = x + 4
                x = d + length
                if (x > end) break
                when (id) {
                    0x0001 -> {
                        if (size == 0xFFFFFFFFL && d + 8 <= x) { size = u64(b, d); d += 8 }
                        if (packed == 0xFFFFFFFFL && d + 8 <= x) { packed = u64(b, d); d += 8 }
                        if (offset == 0xFFFFFFFFL && d + 8 <= x) offset = u64(b, d)
                    }
                    0x9901 -> if (length >= 7) {
                        checked = u16(b, d) != 2
                        aes = when (b[d + 4].toInt()) { 1 -> 16; 2 -> 24; else -> 32 }
                        method = u16(b, d + 5)
                    }
                    // The name in Unicode, next to the one in an old code page.
                    0x7075 -> if (name == null && length > 5 && u32(b, d + 1) == CRC32().apply { update(bytes) }.value) name = String(b, d + 5, length - 5, Charsets.UTF_8)
                }
            }
            val time = u16(b, p + 12)
            Entry(name ?: decode(bytes, charset) ?: String(bytes, charset), method, flags, u32(b, p + 16), packed, size, offset, millis(u16(b, p + 14), time), time, aes, checked)
        }
    }

    /**
     * The content of [entry]. The stream has the file open for itself, so several can be read at the same time. A damaged
     * file ends in an exception, except without [check], when what can be read of it is better than nothing.
     */
    fun open(entry: Entry, password: String? = null, check: Boolean = true): InputStream {
        if (entry.locked && password == null) throw ZipPasswordException()
        if (entry.method != 0 && entry.method != 8) throw UnknownPackingException(entry.method)
        val f = RandomAccessFile(file, "r")
        try {
            val head = ByteArray(30)
            f.seek(entry.offset + shift)
            f.readFully(head)
            if (u32(head, 0) != 0x04034b50L) throw IOException("Damaged zip archive")
            val from = entry.offset + shift + 30 + u16(head, 26) + u16(head, 28)
            fun part() = Part(f, from, entry.packed)
            val data = when {
                !entry.locked -> part()
                entry.aes > 0 -> bytesOf(password!!).firstNotNullOfOrNull { AesInput.open(part(), entry, it) } ?: throw ZipPasswordException()
                else -> bytesOf(password!!).firstNotNullOfOrNull { OldInput.open(part(), entry, it) } ?: throw ZipPasswordException()
            }
            val open = if (entry.method == 8) Unpacked(data) else data
            // One read with a password that was right only by chance must not pass for a good one.
            return if (entry.checked && check || entry.locked) Checked(open, entry) else open
        } catch (e: Throwable) {
            f.close()
            throw e
        }
    }

    /** Letters outside ASCII are written differently by different programs. */
    private fun bytesOf(password: String): List<ByteArray> =
        listOf(password.toByteArray(), password.toByteArray(old), password.toByteArray(Charsets.ISO_8859_1)).distinctBy { it.toList() }

    private val old = oldCharset(language)

    /** The packed bytes of one file. */
    private class Part(private val f: RandomAccessFile, private var at: Long, private var left: Long) : InputStream() {
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) return -1
            f.seek(at)
            val n = f.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            at += n
            left -= n
            return n
        }
        override fun available() = minOf(left, Int.MAX_VALUE.toLong()).toInt()
        override fun close() = f.close()
    }

    private class Unpacked(data: InputStream) : InflaterInputStream(data, Inflater(true), 16 * 1024) {
        private var padded = false
        override fun fill() {
            len = `in`.read(buf, 0, buf.size)
            if (len < 0) {
                // The unpacker wants one more byte at the end.
                if (padded) throw EOFException("Damaged file in the archive")
                padded = true
                buf[0] = 0
                len = 1
            }
            inf.setInput(buf, 0, len)
        }
        override fun close() { super.close(); inf.end() }
    }

    private class Checked(data: InputStream, private val entry: Entry) : FilterInputStream(data) {
        private val sum = CRC32()
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = try {
                `in`.read(b, off, len)
            } catch (e: ZipException) {
                throw if (entry.locked) ZipPasswordException() else e
            }
            if (n > 0) sum.update(b, off, n)
            if (n < 0 && entry.checked && sum.value != entry.crc) throw if (entry.locked) ZipPasswordException() else IOException("Damaged file in the archive")
            return n
        }
        override fun skip(n: Long): Long {
            var left = n
            val buffer = ByteArray(8192)
            while (left > 0) left -= read(buffer, 0, minOf(left, buffer.size.toLong()).toInt()).also { if (it < 0) return n - left }
            return n
        }
        override fun markSupported() = false
    }

    /** The encryption zip files have had since the beginning. */
    private class OldInput(data: InputStream, key: ByteArray) : FilterInputStream(data) {
        private var a = 0x12345678
        private var b = 0x23456789
        private var c = 0x34567890

        init { key.forEach { next(it.toInt()) } }

        private fun next(byte: Int) {
            a = crc(a, byte)
            b = (b + (a and 0xFF)) * 134775813 + 1
            c = crc(c, b ushr 24)
        }

        private fun plain(byte: Int): Int {
            val t = (c or 2) and 0xFFFF
            val p = (byte xor (t * (t xor 1) ushr 8)) and 0xFF
            next(p)
            return p
        }

        override fun read(): Int = `in`.read().let { if (it < 0) it else plain(it) }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = `in`.read(b, off, len)
            for (i in off until off + n) b[i] = plain(b[i].toInt() and 0xFF).toByte()
            return n
        }
        override fun markSupported() = false

        companion object {
            private val TABLE = IntArray(256) { i -> var v = i; repeat(8) { v = if (v and 1 != 0) (v ushr 1) xor 0xEDB88320.toInt() else v ushr 1 }; v }
            private fun crc(v: Int, byte: Int) = (v ushr 8) xor TABLE[(v xor byte) and 0xFF]

            /** Null when the password is wrong. */
            fun open(data: InputStream, entry: Entry, key: ByteArray): InputStream? {
                val s = OldInput(data, key)
                var last = -1
                repeat(12) { last = s.read() }
                return s.takeIf { last == entry.check }
            }
        }
    }

    /** WinZip's encryption: AES in counter mode, with a code at the end that shows whether anything was changed. */
    private class AesInput(private val data: InputStream, private var left: Long, key: ByteArray, macKey: ByteArray) : InputStream() {
        private val cipher = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        private val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(macKey, "HmacSHA1")) }
        private val counter = ByteArray(16)
        private var pad = ByteArray(16)
        private var used = 16
        private var checked = false
        private val one = ByteArray(1)

        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) {
                if (!checked) {
                    checked = true
                    val code = data.readN(10)
                    if (!mac.doFinal().copyOf(10).contentEquals(code)) throw IOException("Damaged file in the archive")
                }
                return -1
            }
            val n = data.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
            mac.update(b, off, n)
            for (i in off until off + n) {
                if (used == 16) {
                    var k = 0
                    while (++counter[k] == 0.toByte()) k++
                    pad = cipher.doFinal(counter)
                    used = 0
                }
                b[i] = (b[i].toInt() xor pad[used++].toInt()).toByte()
            }
            return n
        }

        override fun close() = data.close()

        companion object {
            /** Null when the password is wrong. */
            fun open(data: InputStream, entry: Entry, password: ByteArray): InputStream? {
                val salt = data.readN(entry.aes / 2)
                val check = data.readN(2)
                val keys = derive(password, salt, 2 * entry.aes + 2)
                if (keys[2 * entry.aes] != check[0] || keys[2 * entry.aes + 1] != check[1]) return null
                return AesInput(data, entry.packed - salt.size - 12, keys.copyOf(entry.aes), keys.copyOfRange(entry.aes, 2 * entry.aes))
            }

            private fun derive(password: ByteArray, salt: ByteArray, length: Int): ByteArray {
                // A key may not be empty; zeros at its end do not change it.
                val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA1")) }
                val out = ByteArrayOutputStream()
                var block = 1
                while (out.size() < length) {
                    mac.update(salt)
                    var u = mac.doFinal(ByteBuffer.allocate(4).putInt(block++).array())
                    val t = u.copyOf()
                    repeat(999) {
                        u = mac.doFinal(u)
                        for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
                    }
                    out.write(t)
                }
                return out.toByteArray().copyOf(length)
            }
        }
    }

    companion object {
        private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or (b[at + 1].toInt() and 0xFF shl 8)
        private fun u32(b: ByteArray, at: Int) = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)
        private fun u64(b: ByteArray, at: Int) = u32(b, at) or (u32(b, at + 4) shl 32)

        private fun InputStream.readN(n: Int): ByteArray {
            val b = ByteArray(n)
            var at = 0
            while (at < n) at += read(b, at, n - at).also { if (it < 0) throw EOFException() }
            return b
        }

        private fun decode(b: ByteArray, charset: Charset): String? = runCatching {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
        }.getOrNull()

        private fun millis(date: Int, time: Int): Long =
            if (date == 0) 0 else GregorianCalendar(1980 + (date shr 9), ((date shr 5) and 15) - 1, date and 31, time shr 11, (time shr 5) and 63, (time and 31) * 2).apply { set(Calendar.MILLISECOND, 0) }.timeInMillis

        /** What Windows writes names in when the archive does not use Unicode, in the [language] of the reader. */
        fun oldCharset(language: String): Charset {
            val name = when (language.lowercase()) {
                "tr", "az" -> "IBM857"
                "de", "fr", "es", "pt", "it", "nl", "da", "sv", "nb", "nn", "no", "fi", "is", "ca", "eu", "gl", "in", "id", "ms", "sw", "tl", "fil" -> "IBM850"
                "pl", "cs", "sk", "hu", "ro", "sl", "hr", "bs", "sq" -> "IBM852"
                "ru", "uk", "be", "bg", "kk", "ky", "mn", "tt", "sr", "mk" -> "IBM866"
                "el" -> "IBM737"
                "he", "iw" -> "IBM862"
                "lt", "lv", "et" -> "IBM775"
                "ja" -> "windows-31j"
                "zh" -> "GB18030"
                "ko" -> "x-windows-949"
                "th" -> "x-windows-874"
                "vi" -> "windows-1258"
                else -> "IBM437"
            }
            return runCatching { Charset.forName(name) }.getOrElse { Charset.forName("IBM437") }
        }
    }
}
