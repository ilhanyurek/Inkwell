package com.office.core.image

import java.util.zip.GZIPInputStream

/** The kinds of picture files in documents. They are told by their first bytes: the names are not always right, and some have no ending at all. */
enum class PictureKind(/** The ending of such files. */ val ending: String, val type: String) {
    PNG("png", "image/png"),
    JPEG("jpeg", "image/jpeg"),
    GIF("gif", "image/gif"),
    BMP("bmp", "image/bmp"),
    TIFF("tiff", "image/tiff"),
    EMF("emf", "image/x-emf"),
    WMF("wmf", "image/x-wmf"),
    PACKED_EMF("emz", "image/x-emz"),
    PACKED_WMF("wmz", "image/x-wmz"),
    SVG("svg", "image/svg+xml"),
    WEBP("webp", "image/webp"),
    /** The metafiles of LibreOffice. */
    SVM("svm", "image/x-svm"),
    OTHER("bin", "application/octet-stream");

    /** Every version of Office shows it. */
    val common: Boolean get() = ordinal <= PACKED_WMF.ordinal

    companion object {
        fun of(b: ByteArray): PictureKind {
            fun word(at: Int, w: String) = b.size >= at + w.length && w.indices.all { b[at + it].toInt() == w[it].code }
            fun bytes(vararg v: Int) = b.size > v.size && v.indices.all { b[it].toInt() and 0xFF == v[it] }
            return when {
                bytes(0x89, 0x50, 0x4E, 0x47) -> PNG
                bytes(0xFF, 0xD8) -> JPEG
                word(0, "GIF8") -> GIF
                word(0, "BM") -> BMP
                bytes(0x49, 0x49, 0x2A, 0) || bytes(0x4D, 0x4D, 0, 0x2A) -> TIFF
                bytes(1, 0, 0, 0) && word(40, " EMF") -> EMF
                bytes(0xD7, 0xCD, 0xC6, 0x9A) || bytes(1, 0, 9, 0) || bytes(2, 0, 9, 0) -> WMF
                word(0, "RIFF") && word(8, "WEBP") -> WEBP
                word(0, "VCLMTF") -> SVM
                bytes(0x1F, 0x8B) -> when (runCatching { GZIPInputStream(b.inputStream()).use { s -> ByteArray(64).also { s.read(it) } } }.getOrNull()?.let(::of)) { EMF -> PACKED_EMF; WMF -> PACKED_WMF; SVG -> SVG; else -> OTHER }
                b.isNotEmpty() && String(b, 0, minOf(b.size, 1024), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t').let { it.startsWith("<svg") || (it.startsWith("<?xml") || it.startsWith("<!")) && "<svg" in it } -> SVG
                else -> OTHER
            }
        }
    }
}
