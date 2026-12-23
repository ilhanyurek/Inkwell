package com.office.core.drawing

/** How large a picture is, read from the first bytes of its file: in dots, and in points as it is meant to be. */
class PictureSize private constructor(val width: Int, val height: Int, perInchX: Double, perInchY: Double) {
    val widthPt: Double = width * 72 / perInchX
    val heightPt: Double = height * 72 / perInchY

    companion object {
        private const val SCREEN = 96.0

        /** Tells the middle of all colours of a picture, which takes a decoder that only the app has. */
        @Volatile var tone: ((ByteArray) -> Long?)? = null

        fun of(b: ByteArray): PictureSize? = runCatching { png(b) ?: jpeg(b) ?: gif(b) ?: bmp(b) ?: webp(b) }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }

        private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
        private fun big16(b: ByteArray, at: Int) = u8(b, at) shl 8 or u8(b, at + 1)
        private fun big32(b: ByteArray, at: Int) = big16(b, at) shl 16 or big16(b, at + 2)
        private fun small16(b: ByteArray, at: Int) = u8(b, at) or (u8(b, at + 1) shl 8)
        private fun small32(b: ByteArray, at: Int) = small16(b, at) or (small16(b, at + 2) shl 16)
        private fun word(b: ByteArray, at: Int, w: String) = b.size >= at + w.length && w.indices.all { b[at + it].toInt() == w[it].code }
        private fun perInch(perMetre: Int) = if (perMetre in 400..400000) perMetre * 0.0254 else SCREEN

        private fun png(b: ByteArray): PictureSize? {
            if (!word(b, 1, "PNG")) return null
            var x = SCREEN
            var y = SCREEN
            var at = 8
            while (at + 12 < b.size && !word(b, at + 4, "IDAT")) {
                if (word(b, at + 4, "pHYs") && u8(b, at + 16) == 1) { x = perInch(big32(b, at + 8)); y = perInch(big32(b, at + 12)) }
                val size = big32(b, at)
                if (size < 0) break
                at += size + 12
            }
            return PictureSize(big32(b, 16), big32(b, 20), x, y)
        }

        private fun jpeg(b: ByteArray): PictureSize? {
            if (b.size < 4 || big16(b, 0) != 0xFFD8) return null
            var x = SCREEN
            var y = SCREEN
            var at = 2
            while (at + 9 < b.size) {
                if (u8(b, at) != 0xFF) { at++; continue }
                val kind = u8(b, at + 1)
                if (kind == 0xFF || kind == 0x01 || kind in 0xD0..0xD8) { at += if (kind == 0xFF) 1 else 2; continue }
                if (kind == 0xE0 && word(b, at + 4, "JFIF")) {
                    val times = when (u8(b, at + 11)) { 1 -> 1.0; 2 -> 2.54; else -> 0.0 }
                    if (times > 0 && big16(b, at + 12) > 10 && big16(b, at + 14) > 10) { x = big16(b, at + 12) * times; y = big16(b, at + 14) * times }
                }
                if (kind in 0xC0..0xCF && kind != 0xC4 && kind != 0xC8 && kind != 0xCC) return PictureSize(big16(b, at + 7), big16(b, at + 5), x, y)
                at += 2 + big16(b, at + 2)
            }
            return null
        }

        private fun gif(b: ByteArray) = if (word(b, 0, "GIF8")) PictureSize(small16(b, 6), small16(b, 8), SCREEN, SCREEN) else null

        private fun bmp(b: ByteArray) = if (word(b, 0, "BM") && b.size > 46) PictureSize(small32(b, 18), kotlin.math.abs(small32(b, 22)), perInch(small32(b, 38)), perInch(small32(b, 42))) else null

        private fun webp(b: ByteArray): PictureSize? {
            if (!word(b, 0, "RIFF") || !word(b, 8, "WEBP")) return null
            return when {
                word(b, 12, "VP8X") -> PictureSize((small32(b, 24) and 0xFFFFFF) + 1, (small32(b, 26) ushr 8) + 1, SCREEN, SCREEN)
                word(b, 12, "VP8L") -> small32(b, 21).let { PictureSize((it and 0x3FFF) + 1, (it ushr 14 and 0x3FFF) + 1, SCREEN, SCREEN) }
                else -> PictureSize(small16(b, 26) and 0x3FFF, small16(b, 28) and 0x3FFF, SCREEN, SCREEN)
            }
        }
    }
}
