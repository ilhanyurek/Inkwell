package com.office.core.text

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** How a text file is written: its encoding, whether a mark for that comes first, and what ends a line. */
data class TextFormat(val charset: Charset = Charsets.UTF_8, val mark: Boolean = false, val newline: String = "\n") {

    /** [text] with `\n` between its lines as bytes. Letters that the encoding lacks make the file a UTF-8 one. */
    fun encode(text: String): ByteArray {
        val lines = if (newline == "\n") text else text.replace("\n", newline)
        val encoder = charset.newEncoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPORT)
        val body = try {
            encoder.encode(CharBuffer.wrap(lines)).let { b -> ByteArray(b.remaining()).also { b.get(it) } }
        } catch (_: CharacterCodingException) {
            return MARK_8 + lines.toByteArray(Charsets.UTF_8)
        }
        return if (!mark) body else when (charset) {
            Charsets.UTF_16LE -> MARK_LE
            Charsets.UTF_16BE -> MARK_BE
            Charsets.UTF_8 -> MARK_8
            else -> ByteArray(0)
        } + body
    }

    companion object {
        private val MARK_8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        private val MARK_LE = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        private val MARK_BE = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

        /** What Excel and Notepad on Windows open with the right letters. */
        val WINDOWS = TextFormat(Charsets.UTF_8, mark = true, newline = "\r\n")

        private fun ByteArray.startsWith(o: ByteArray) = size >= o.size && o.indices.all { this[it] == o[it] }

        /** The text of a file, its lines ending in `\n`, and how the file was written. */
        fun read(bytes: ByteArray, locale: Locale = Locale.getDefault()): Pair<String, TextFormat> {
            val charset: Charset
            var skip = 0
            when {
                bytes.startsWith(MARK_8) -> { charset = Charsets.UTF_8; skip = 3 }
                bytes.startsWith(MARK_LE) -> { charset = Charsets.UTF_16LE; skip = 2 }
                bytes.startsWith(MARK_BE) -> { charset = Charsets.UTF_16BE; skip = 2 }
                else -> charset = wide(bytes) ?: if (isUtf8(bytes)) Charsets.UTF_8 else old(locale)
            }
            val text = String(bytes, skip, bytes.size - skip, charset)
            return normalized(text) to TextFormat(charset, skip > 0, newline(text))
        }

        fun normalized(s: String) = if (s.indexOf('\r') < 0) s else s.replace("\r\n", "\n").replace('\r', '\n')

        /** The line ending that is used most. */
        fun newline(text: String): String {
            var both = 0
            var cr = 0
            var lf = 0
            var i = 0
            while (i < text.length) {
                when (text[i]) {
                    '\r' -> if (i + 1 < text.length && text[i + 1] == '\n') { both++; i++ } else cr++
                    '\n' -> lf++
                }
                i++
            }
            return if (both > 0 && both >= lf && both >= cr) "\r\n" else if (cr > lf) "\r" else "\n"
        }

        private fun isUtf8(bytes: ByteArray): Boolean = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: CharacterCodingException) {
            false
        }

        /** Two bytes per letter without a mark show as a zero in every other byte. */
        private fun wide(bytes: ByteArray): Charset? {
            val n = minOf(bytes.size, 2000) / 2
            if (n < 2 || bytes.size % 2 != 0) return null
            val first = (0 until n).count { bytes[it * 2] == 0.toByte() }
            val second = (0 until n).count { bytes[it * 2 + 1] == 0.toByte() }
            return if (second > n * 0.4 && first == 0) Charsets.UTF_16LE else if (first > n * 0.4 && second == 0) Charsets.UTF_16BE else null
        }

        /** The encoding files had before UTF-8 where [locale] is spoken; Turkish for the languages of Western Europe too, which it differs from in six letters. */
        fun old(locale: Locale): Charset {
            val name = when (locale.language) {
                "ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "tg", "mn" -> "windows-1251"
                "ar", "fa", "ur", "ps", "ug" -> "windows-1256"
                "pl", "cs", "sk", "hu", "ro", "hr", "sl", "bs", "sq" -> "windows-1250"
                "el" -> "windows-1253"
                "he", "iw", "yi" -> "windows-1255"
                "vi" -> "windows-1258"
                "th" -> "windows-874"
                "lt", "lv", "et" -> "windows-1257"
                "ja" -> "windows-31j"
                "ko" -> "x-windows-949"
                "zh" -> if (locale.country in setOf("TW", "HK", "MO") || locale.script == "Hant") "Big5" else "GB18030"
                else -> "windows-1254"
            }
            return runCatching { Charset.forName(name) }.getOrNull() ?: runCatching { Charset.forName("windows-1254") }.getOrDefault(Charsets.ISO_8859_1)
        }
    }
}
