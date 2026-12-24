package com.office.core.doc

import com.office.core.ole.ArtProps
import com.office.core.ole.Bin
import com.office.core.ole.Blips
import com.office.core.ole.Rec
import com.office.core.word.WordPackage
import com.office.core.word.WordValues
import com.office.core.xml.xmlEscape
import kotlin.math.roundToInt

/** The fonts of an old Word file, by their numbers. */
internal class DocFonts(file: DocFile) {
    private class Font(val name: String, val other: String, val flags: Int, val letters: Int, val look: String)

    private val all: List<Font> = runCatching { read(file) }.getOrDefault(emptyList())
    val names: List<String> = all.map { it.name }

    private fun read(file: DocFile): List<Font> {
        val t = file.table
        val (at, size) = file.position(0x112)
        if (size < 4) return emptyList()
        var p = if (t.u16(at) == 0xFFFF) at + 2 else at
        val count = t.u16(p)
        p += 4
        val list = ArrayList<Font>()
        for (i in 0 until count) {
            if (p >= at + size) break
            val length = t.u8(p)
            val from = p + 1
            fun name(n: Int): String { val s = StringBuilder(); var o = from + 39 + n * 2; while (o + 1 < from + length && t.u16(o) != 0) { s.append(t.u16(o).toChar()); o += 2 }; return s.toString() }
            val other = t.u8(from + 4)
            list += Font(name(0), if (other in 1..64) name(other) else "", t.u8(from), t.u8(from + 3), (0 until 10).joinToString("") { "%02X".format(t.u8(from + 5 + it)) })
            p = from + length
        }
        return list
    }

    fun write(part: WordPackage.Part) {
        val done = HashSet<String>()
        for (f in all) {
            if (f.name.isEmpty() || !done.add(f.name)) continue
            part.xml.append("<w:font w:name=\"${xmlEscape(f.name, attribute = true)}\">")
            if (f.other.isNotEmpty()) part.xml.append("<w:altName w:val=\"${xmlEscape(f.other, attribute = true)}\"/>")
            if (f.look.any { it != '0' }) part.xml.append("<w:panose1 w:val=\"${f.look}\"/>")
            part.xml.append("<w:charset w:val=\"${"%02X".format(f.letters)}\"/>")
            part.xml.append("<w:family w:val=\"${listOf("auto", "roman", "swiss", "modern", "script", "decorative").getOrElse(f.flags ushr 4 and 7) { "auto" }}\"/>")
            part.xml.append("<w:pitch w:val=\"${listOf("default", "fixed", "variable").getOrElse(f.flags and 3) { "default" }}\"/></w:font>")
        }
    }
}

/** The pictures of an old Word file. */
internal class DocPictures(private val file: DocFile, private val out: WordPackage, private val shapes: DocShapes) {

    /** The picture that is described at [at] in the stream of data, as a part of the line it stands in. */
    fun inline(at: Int, part: WordPackage.Part): String? {
        val d = file.data
        val size = d.i32(at)
        val head = d.u16(at + 4)
        if (at < 0 || head < 0x2E || size <= head || at + head >= d.b.size) return null
        val end = minOf(at.toLong() + size, d.b.size.toLong()).toInt()
        val kind = d.u16(at + 6)
        // The size of the whole picture in twips, and what became of it in the end, in thousandths.
        fun size(goal: Int, first: Int, last: Int, share: Int) = (d.u16(at + goal) - d.i16(at + first) - d.i16(at + last)).coerceAtLeast(1) * (d.u16(at + share).takeIf { it != 0 } ?: 1000) / 1000.0
        val wide = size(0x1C, 0x24, 0x28, 0x20)
        val high = size(0x1E, 0x26, 0x2A, 0x22)
        var look: ArtProps? = null
        val image: ByteArray?
        if (kind == 0x64 || kind == 0x66) {
            var p = at + head
            if (kind == 0x66) p += 1 + d.u8(p)
            val records = Rec.list(d, p, end)
            val shape = records.firstOrNull { it.type == 0xF004 }
            look = shape?.let { ArtProps.of(it.children) }
            image = records.filter { it.type != 0xF004 }.firstNotNullOfOrNull(::blip)
            // Lines from side to side and letters of any form are shapes too.
            if (image == null && shape != null) return shapes.inline(shape, wide, high, part)
        } else image = if (kind == 8) Blips.placed(d.b.copyOfRange(at + head, end), (wide * 635).toInt(), (high * 635).toInt()) else null
        if (image == null) return null
        // What is cut off on the left, at the top, on the right and at the bottom, as a share of the whole picture.
        val cut = look?.let { p -> floatArrayOf(p.fixed(0x0102) ?: 0f, p.fixed(0x0100) ?: 0f, p.fixed(0x0103) ?: 0f, p.fixed(0x0101) ?: 0f) }
        val w = (wide * 635).toLong().coerceAtLeast(12700)
        val h = (high * 635).toLong().coerceAtLeast(12700)
        return "<w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$w\" cy=\"$h\"/>" + picture(image, look, cut, frame(d, at) ?: look?.let(shapes::frame) ?: "", w, h, part) + "</wp:inline></w:drawing>"
    }

    private fun blip(r: Rec): ByteArray? = Blips.read(r)?.first ?: if (r.type == 0xF007) {
        // An entry of the list of pictures: 36 bytes and a name stand in front of the picture itself.
        val from = r.data + 36 + r.u8(33)
        Rec.at(r.b, from, r.end)?.let { Blips.read(it)?.first }
    } else null

    /** The lines around the picture that is described at [at]; they are the same on all sides. */
    private fun frame(d: Bin, at: Int): String? {
        val kind = d.u8(at + 0x2F)
        val width = d.u8(at + 0x2E)
        return if (kind == 0 || kind == 0xFF || width == 0) null else shapes.line(width * 12700L / 8, WordValues.color(d.u8(at + 0x30)).takeIf { it.length == 6 } ?: "000000")
    }

    private fun picture(image: ByteArray, look: ArtProps?, cut: FloatArray?, frame: String, w: Long, h: Long, part: WordPackage.Part): String {
        val id = out.id()
        val about = look?.text(0x0381)?.let { " descr=\"${xmlEscape(it, attribute = true)}\"" } ?: ""
        fun share(v: Float) = (v * 100_000).roundToInt()
        val edges = if (cut == null || cut.all { it == 0f }) "" else "<a:srcRect l=\"${share(cut[0])}\" t=\"${share(cut[1])}\" r=\"${share(cut[2])}\" b=\"${share(cut[3])}\"/>"
        return "<wp:docPr id=\"$id\" name=\"Picture $id\"$about/><a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic>" +
            "<pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"Picture $id\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip r:embed=\"${part.picture(image)}\"${look?.let(shapes::changes)?.ifEmpty { null }?.let { ">$it</a:blip>" } ?: "/>"}$edges<a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$w\" cy=\"$h\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom>$frame</pic:spPr></pic:pic></a:graphicData></a:graphic>"
    }
}

/** What an old Word file says about the fields of a form. */
internal object DocForms {
    fun read(d: Bin, start: Int): String {
        val head = d.u16(start + 4)
        var at = start + head
        val end = start + d.i32(start)
        if (start < 0 || d.i32(at) != -1) return ""
        val bits = d.u16(at + 4)
        val kind = bits and 3
        val chosen = bits ushr 2 and 31
        val most = d.u16(at + 6)
        val size = d.u16(at + 8)
        at += 10
        fun text(): String { val n = d.u16(at); if (n > 5000 || at + 2 + n * 2 > end) return ""; val s = String(CharArray(n) { d.u16(at + 2 + it * 2).toChar() }); at += 2 + (n + 1) * 2; return s }
        fun value(s: String) = xmlEscape(s, attribute = true)
        val name = text()
        val plain = if (kind == 0) text() else ""
        val first = if (kind != 0) d.u16(at).also { at += 2 } else 0
        val format = text()
        repeat(4) { text() }
        val x = StringBuilder("<w:name w:val=\"${value(name)}\"/>")
        x.append(if (bits and 0x200 != 0) "<w:enabled w:val=\"0\"/>" else "<w:enabled/>").append("<w:calcOnExit w:val=\"${bits ushr 14 and 1}\"/>")
        when (kind) {
            0 -> {
                x.append("<w:textInput>")
                listOf("regular", "number", "date", "currentTime", "currentDate", "calculated").getOrNull(bits ushr 11 and 7)?.takeIf { it != "regular" }?.let { x.append("<w:type w:val=\"$it\"/>") }
                if (plain.isNotEmpty()) x.append("<w:default w:val=\"${value(plain)}\"/>")
                if (most != 0) x.append("<w:maxLength w:val=\"$most\"/>")
                if (format.isNotEmpty()) x.append("<w:format w:val=\"${value(format)}\"/>")
                x.append("</w:textInput>")
            }
            1 -> {
                x.append("<w:checkBox>").append(if (bits and 0x400 != 0 && size > 0) "<w:size w:val=\"$size\"/>" else "<w:sizeAuto/>").append("<w:default w:val=\"${first.coerceIn(0, 1)}\"/>")
                if (chosen < 2) x.append("<w:checked w:val=\"$chosen\"/>")
                x.append("</w:checkBox>")
            }
            2 -> {
                x.append("<w:ddList>")
                if (chosen != 25) x.append("<w:result w:val=\"$chosen\"/>")
                x.append("<w:default w:val=\"$first\"/>")
                if (d.u16(at) == 0xFFFF) {
                    val count = d.u16(at + 2)
                    at += 6
                    for (i in 0 until count.coerceAtMost(25)) {
                        val n = d.u16(at)
                        if (at + 2 + n * 2 > end) break
                        x.append("<w:listEntry w:val=\"${value(String(CharArray(n) { d.u16(at + 2 + it * 2).toChar() }))}\"/>")
                        at += 2 + n * 2
                    }
                }
                x.append("</w:ddList>")
            }
        }
        return "<w:ffData>$x</w:ffData>"
    }
}
