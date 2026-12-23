package com.office.core.drawing

import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The colours, fonts and styles that all slides of a presentation have in common. */
class Theme(
    val colors: Map<String, Long>,
    val majorFont: String?,
    val minorFont: String?,
    internal val fills: List<XmlElement> = emptyList(),
    internal val lines: List<XmlElement> = emptyList(),
    internal val effects: List<XmlElement> = emptyList(),
    internal val backgrounds: List<XmlElement> = emptyList(),
    /** Finds the pictures that the fills of the theme are made of. */
    internal val picture: (String) -> Pair<ByteArray, String>? = { null },
) {
    /** The name of a font, also when it stands for one of the theme such as "+mj-lt". */
    fun font(name: String?): String? = when {
        name.isNullOrBlank() -> null
        name.startsWith("+mj") -> majorFont
        name.startsWith("+mn") -> minorFont
        else -> name
    }

    /** This theme with what [root] has in place of it: charts and slides may bring colours, fonts or styles of their own. */
    internal fun over(root: XmlElement?, picture: (String) -> Pair<ByteArray, String>? = { null }): Theme {
        if (root == null) return this
        val own = read(root, picture)
        fun has(name: String) = root.child(name) != null
        val (fonts, styles) = has("fontScheme") to has("fmtScheme")
        return Theme(
            if (has("clrScheme")) own.colors else colors, if (fonts) own.majorFont else majorFont, if (fonts) own.minorFont else minorFont,
            if (styles) own.fills else fills, if (styles) own.lines else lines, if (styles) own.effects else effects, if (styles) own.backgrounds else backgrounds,
            if (styles) own.picture else this.picture,
        )
    }

    companion object {
        internal fun read(root: XmlElement?, picture: (String) -> Pair<ByteArray, String>? = { null }): Theme {
            val parts = root?.child("themeElements") ?: root
            val colors = HashMap(PLAIN)
            for (c in parts?.child("clrScheme")?.elements.orEmpty()) Palette.plain(c.elements.firstOrNull())?.let { colors[c.localName] = it }
            val fonts = parts?.child("fontScheme")
            val styles = parts?.child("fmtScheme")
            fun font(kind: String) = fonts?.path(kind, "latin")?.attr("typeface")?.takeIf { it.isNotBlank() }
            return Theme(
                colors, font("majorFont"), font("minorFont"),
                styles?.child("fillStyleLst")?.elements.orEmpty(), styles?.child("lnStyleLst")?.elements.orEmpty(),
                styles?.child("effectStyleLst")?.elements.orEmpty(), styles?.child("bgFillStyleLst")?.elements.orEmpty(), picture,
            )
        }

        private val PLAIN = mapOf(
            "dk1" to 0xFF000000, "lt1" to 0xFFFFFFFF, "dk2" to 0xFF44546A, "lt2" to 0xFFE7E6E6,
            "accent1" to 0xFF4472C4, "accent2" to 0xFFED7D31, "accent3" to 0xFFA5A5A5, "accent4" to 0xFFFFC000, "accent5" to 0xFF5B9BD5, "accent6" to 0xFF70AD47,
            "hlink" to 0xFF0563C1, "folHlink" to 0xFF954F72,
        )
    }
}

/**
 * Turns what a file says about a colour into ARGB. [map] tells which colour of the [theme] a slide means by names such as
 * "tx1", and [own] is the one that a style leaves to the shape that uses it.
 */
class Palette(val theme: Theme, internal val map: Map<String, String> = emptyMap(), private val own: Long? = null) {

    fun with(own: Long?): Palette = Palette(theme, map, own)

    /** A colour of the theme by its name, such as "accent1" or "tx1". */
    fun named(name: String): Long? = when (name) {
        "phClr" -> own
        else -> theme.colors[map[name] ?: SAME[name] ?: name]
    }

    /** The first colour among the children of [holder], such as a solid fill. */
    fun inside(holder: XmlElement?): Long? = holder?.elements?.firstNotNullOfOrNull { if (it.localName in KINDS) color(it) else null }

    fun color(el: XmlElement): Long? {
        val base = if (el.localName == "schemeClr") named(el.attr("val") ?: return null) else plain(el)
        return changed(base ?: return null, el.elements)
    }

    companion object {
        private val KINDS = setOf("srgbClr", "schemeClr", "sysClr", "prstClr", "hslClr", "scrgbClr")
        private val SAME = mapOf("tx1" to "dk1", "bg1" to "lt1", "tx2" to "dk2", "bg2" to "lt2")

        /** The map from the names slides use to the colours of the theme. */
        fun map(el: XmlElement?): Map<String, String> = el?.attributes.orEmpty().filterKeys { ':' !in it }

        private fun share(el: XmlElement, name: String = "val"): Double {
            val v = el.attr(name) ?: return 0.0
            return (if (v.endsWith("%")) v.dropLast(1).toDoubleOrNull()?.div(100) else v.toDoubleOrNull()?.div(100000)) ?: 0.0
        }

        /** What one sees where [front] covers [back]. */
        fun over(front: Long, back: Long?): Long {
            val a = (front ushr 24 and 0xFF) / 255.0
            val b = ((back ?: 0L) ushr 24 and 0xFF) / 255.0
            if (back == null || a >= 1.0 || b == 0.0) return front
            val all = a + b * (1 - a)
            fun part(shift: Int) = ((front ushr shift and 0xFF) * a + (back ushr shift and 0xFF) * b * (1 - a)) / all / 255
            return argb(all, part(16), part(8), part(0))
        }

        /** A colour that says what it is without a theme. */
        internal fun plain(el: XmlElement?): Long? = when (el?.localName) {
            "srgbClr" -> el.attr("val")?.trim()?.removePrefix("#")?.toLongOrNull(16)?.let { OPAQUE or (it and 0xFFFFFF) }
            "sysClr" -> el.attr("lastClr")?.toLongOrNull(16)?.let { OPAQUE or (it and 0xFFFFFF) } ?: if (el.attr("val") in DARK_SYSTEM) OPAQUE else 0xFFFFFFFF
            "prstClr" -> el.attr("val")?.let(::byName)
            "scrgbClr" -> argb(1.0, encoded(share(el, "r")), encoded(share(el, "g")), encoded(share(el, "b")))
            "hslClr" -> fromHsl(1.0, (el.attr("hue")?.toDoubleOrNull() ?: 0.0) / 21600000, share(el, "sat"), share(el, "lum"))
            else -> null
        }

        private val DARK_SYSTEM = setOf("windowText", "btnText", "menuText", "captionText", "infoText", "windowFrame", "3dDkShadow")
        private const val OPAQUE = 0xFF000000

        fun argb(a: Double, r: Double, g: Double, b: Double): Long {
            fun byte(v: Double) = (v.coerceIn(0.0, 1.0) * 255 + 0.5).toLong()
            return (byte(a) shl 24) or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
        }

        /** The brightness of light from the number a file has for it, and back. */
        private fun linear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        private fun encoded(c: Double) = c.coerceIn(0.0, 1.0).let { if (it <= 0.0031308) it * 12.92 else 1.055 * it.pow(1 / 2.4) - 0.055 }

        private fun changed(base: Long, changes: List<XmlElement>): Long {
            if (changes.isEmpty()) return base
            var a = (base ushr 24 and 0xFF) / 255.0
            var r = (base ushr 16 and 0xFF) / 255.0
            var g = (base ushr 8 and 0xFF) / 255.0
            var b = (base and 0xFF) / 255.0
            fun light(change: (Double) -> Double) {
                r = encoded(change(linear(r)))
                g = encoded(change(linear(g)))
                b = encoded(change(linear(b)))
            }
            fun hsl(change: (DoubleArray) -> Unit) {
                val hsl = toHsl(r, g, b)
                change(hsl)
                val c = fromHsl(1.0, hsl[0], hsl[1].coerceIn(0.0, 1.0), hsl[2].coerceIn(0.0, 1.0))
                r = (c ushr 16 and 0xFF) / 255.0
                g = (c ushr 8 and 0xFF) / 255.0
                b = (c and 0xFF) / 255.0
            }
            for (c in changes) {
                val v = share(c)
                when (c.localName) {
                    "alpha" -> a = v
                    "alphaMod" -> a *= v
                    "alphaOff" -> a += v
                    "tint" -> light { it * v + 1 - v }
                    "shade" -> light { it * v }
                    "lumMod" -> hsl { it[2] *= v }
                    "lumOff" -> hsl { it[2] += v }
                    "lum" -> hsl { it[2] = v }
                    "satMod" -> hsl { it[1] *= v }
                    "satOff" -> hsl { it[1] += v }
                    "sat" -> hsl { it[1] = v }
                    "hueMod" -> hsl { it[0] = (it[0] * v).mod(1.0) }
                    "hueOff" -> hsl { it[0] = (it[0] + (c.attr("val")?.toDoubleOrNull() ?: 0.0) / 21600000).mod(1.0) }
                    "hue" -> hsl { it[0] = ((c.attr("val")?.toDoubleOrNull() ?: 0.0) / 21600000).mod(1.0) }
                    "comp" -> hsl { it[0] = (it[0] + 0.5).mod(1.0) }
                    "inv" -> light { 1 - it }
                    "gray" -> encoded(0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)).let { r = it; g = it; b = it }
                    "red" -> r = encoded(v)
                    "green" -> g = encoded(v)
                    "blue" -> b = encoded(v)
                    "redMod" -> r = encoded(linear(r) * v)
                    "greenMod" -> g = encoded(linear(g) * v)
                    "blueMod" -> b = encoded(linear(b) * v)
                    "redOff" -> r = encoded(linear(r) + v)
                    "greenOff" -> g = encoded(linear(g) + v)
                    "blueOff" -> b = encoded(linear(b) + v)
                }
            }
            return argb(a, r, g, b)
        }

        private fun toHsl(r: Double, g: Double, b: Double): DoubleArray {
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val l = (hi + lo) / 2
            val d = hi - lo
            if (d < 1e-9) return doubleArrayOf(0.0, 0.0, l)
            val s = d / (1 - abs(2 * l - 1)).coerceAtLeast(1e-9)
            val h = when (hi) { r -> ((g - b) / d).mod(6.0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
            return doubleArrayOf(h / 6, s, l)
        }

        private fun fromHsl(a: Double, h: Double, s: Double, l: Double): Long {
            val c = (1 - abs(2 * l - 1)) * s
            val x = c * (1 - abs((h * 6).mod(2.0) - 1))
            val m = l - c / 2
            val (r, g, b) = when ((h * 6).toInt().mod(6)) {
                0 -> Triple(c, x, 0.0); 1 -> Triple(x, c, 0.0); 2 -> Triple(0.0, c, x)
                3 -> Triple(0.0, x, c); 4 -> Triple(x, 0.0, c); else -> Triple(c, 0.0, x)
            }
            return argb(a, r + m, g + m, b + m)
        }

        /** [a] and [b] mixed, with a [share] of the second. */
        fun mix(a: Long, b: Long, share: Double): Long {
            fun part(shift: Int) = ((a ushr shift and 0xFF) * (1 - share) + (b ushr shift and 0xFF) * share) / 255
            return argb(part(24), part(16), part(8), part(0))
        }

        /** A colour by the name CSS has for it; the file format shortens "dark", "light" and "medium". */
        fun byName(name: String): Long? {
            val n = name.lowercase().replace("grey", "gray")
            return NAMED[n] ?: NAMED[
                when {
                    n.startsWith("dk") -> "dark" + n.drop(2)
                    n.startsWith("lt") -> "light" + n.drop(2)
                    n.startsWith("med") -> "medium" + n.drop(3)
                    else -> n
                },
            ]
        }

        private val NAMED: Map<String, Long> by lazy {
            ("aliceblue F0F8FF antiquewhite FAEBD7 aqua 00FFFF aquamarine 7FFFD4 azure F0FFFF beige F5F5DC bisque FFE4C4 black 000000 blanchedalmond FFEBCD blue 0000FF " +
                "blueviolet 8A2BE2 brown A52A2A burlywood DEB887 cadetblue 5F9EA0 chartreuse 7FFF00 chocolate D2691E coral FF7F50 cornflowerblue 6495ED cornsilk FFF8DC crimson DC143C " +
                "cyan 00FFFF darkblue 00008B darkcyan 008B8B darkgoldenrod B8860B darkgray A9A9A9 darkgreen 006400 darkkhaki BDB76B darkmagenta 8B008B darkolivegreen 556B2F darkorange FF8C00 " +
                "darkorchid 9932CC darkred 8B0000 darksalmon E9967A darkseagreen 8FBC8F darkslateblue 483D8B darkslategray 2F4F4F darkturquoise 00CED1 darkviolet 9400D3 deeppink FF1493 " +
                "deepskyblue 00BFFF dimgray 696969 dodgerblue 1E90FF firebrick B22222 floralwhite FFFAF0 forestgreen 228B22 fuchsia FF00FF gainsboro DCDCDC ghostwhite F8F8FF gold FFD700 " +
                "goldenrod DAA520 gray 808080 green 008000 greenyellow ADFF2F honeydew F0FFF0 hotpink FF69B4 indianred CD5C5C indigo 4B0082 ivory FFFFF0 khaki F0E68C lavender E6E6FA " +
                "lavenderblush FFF0F5 lawngreen 7CFC00 lemonchiffon FFFACD lightblue ADD8E6 lightcoral F08080 lightcyan E0FFFF lightgoldenrodyellow FAFAD2 lightgray D3D3D3 lightgreen 90EE90 " +
                "lightpink FFB6C1 lightsalmon FFA07A lightseagreen 20B2AA lightskyblue 87CEFA lightslategray 778899 lightsteelblue B0C4DE lightyellow FFFFE0 lime 00FF00 limegreen 32CD32 " +
                "linen FAF0E6 magenta FF00FF maroon 800000 mediumaquamarine 66CDAA mediumblue 0000CD mediumorchid BA55D3 mediumpurple 9370DB mediumseagreen 3CB371 mediumslateblue 7B68EE " +
                "mediumspringgreen 00FA9A mediumturquoise 48D1CC mediumvioletred C71585 midnightblue 191970 mintcream F5FFFA mistyrose FFE4E1 moccasin FFE4B5 navajowhite FFDEAD navy 000080 " +
                "oldlace FDF5E6 olive 808000 olivedrab 6B8E23 orange FFA500 orangered FF4500 orchid DA70D6 palegoldenrod EEE8AA palegreen 98FB98 paleturquoise AFEEEE palevioletred DB7093 " +
                "papayawhip FFEFD5 peachpuff FFDAB9 peru CD853F pink FFC0CB plum DDA0DD powderblue B0E0E6 purple 800080 red FF0000 rosybrown BC8F8F royalblue 4169E1 saddlebrown 8B4513 " +
                "salmon FA8072 sandybrown F4A460 seagreen 2E8B57 seashell FFF5EE sienna A0522D silver C0C0C0 skyblue 87CEEB slateblue 6A5ACD slategray 708090 snow FFFAFA springgreen 00FF7F " +
                "steelblue 4682B4 tan D2B48C teal 008080 thistle D8BFD8 tomato FF6347 turquoise 40E0D0 violet EE82EE wheat F5DEB3 white FFFFFF whitesmoke F5F5F5 yellow FFFF00 yellowgreen 9ACD32")
                .split(' ').chunked(2).associate { (n, v) -> n to (OPAQUE or v.toLong(16)) }
        }

        /** A colour element without a theme behind it, for files that carry the XML of one in a text. */
        internal fun parse(xml: String): Long? = runCatching { plain(XmlParser.parse(xml)) }.getOrNull()
    }
}
