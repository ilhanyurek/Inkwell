package com.office.core.ppt

import com.office.core.drawing.Fill
import com.office.core.drawing.ShapeLook
import com.office.core.ole.Bin
import com.office.core.ole.Cfb
import com.office.core.pptx.Frame
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.pptx.listLook
import com.office.core.text.Alignment

/**
 * Reads PowerPoint 97-2003 (.ppt) presentations into the same model as .pptx: slide text with its
 * formatting, pictures, filled shapes, backgrounds and speaker notes. Charts, OLE objects, metafile
 * pictures and animations are left out.
 */
object PptReader {

    class PasswordProtected : IllegalArgumentException("This presentation is password protected")

    private const val DOCUMENT = 0x03E8
    private const val DOCUMENT_ATOM = 0x03E9
    private const val SLIDE = 0x03EE
    private const val SLIDE_ATOM = 0x03EF
    private const val NOTES = 0x03F0
    private const val SLIDE_PERSIST = 0x03F3
    private const val MAIN_MASTER = 0x03F8
    private const val DRAWING_GROUP = 0x040B
    private const val DRAWING = 0x040C
    private const val COLOR_SCHEME = 0x07F0
    private const val PLACEHOLDER = 0x0BC3
    private const val OUTLINE_TEXT_REF = 0x0F9E
    private const val TEXT_HEADER = 0x0F9F
    private const val TEXT_CHARS = 0x0FA0
    private const val STYLE_TEXT_PROP = 0x0FA1
    private const val TX_MASTER_STYLE = 0x0FA3
    private const val TEXT_BYTES = 0x0FA8
    private const val SLIDE_LIST = 0x0FF0
    private const val USER_EDIT = 0x0FF5
    private const val PERSIST_DIRECTORY = 0x1772
    private const val DGG = 0xF000
    private const val BSTORE = 0xF001
    private const val DG = 0xF002
    private const val SPGR = 0xF003
    private const val SP = 0xF004
    private const val FBSE = 0xF007
    private const val FSPGR = 0xF009
    private const val FSP = 0xF00A
    private const val FOPT = 0xF00B
    private const val TEXTBOX = 0xF00D
    private const val CHILD_ANCHOR = 0xF00F
    private const val CLIENT_ANCHOR = 0xF010
    private const val CLIENT_DATA = 0xF011
    private const val TERTIARY_FOPT = 0xF122

    /** Master units are 1/576 inch. */
    private fun emu(v: Int): Long = v.toLong() * 914400L / 576L

    fun isPpt(bytes: ByteArray): Boolean =
        Cfb.isCfb(bytes) && runCatching { "PowerPoint Document" in Cfb.read(bytes) }.getOrDefault(false)

    fun read(bytes: ByteArray): Presentation {
        val streams = Cfb.read(bytes)
        if ("EncryptedSummary" in streams || "EncryptedPackage" in streams) throw PasswordProtected()
        val doc = streams["PowerPoint Document"] ?: throw IllegalArgumentException("Not a PowerPoint file")
        return Parser(doc, streams["Pictures"] ?: ByteArray(0), streams["Current User"]).presentation()
    }

    private class Rec(val type: Int, val instance: Int, val ver: Int, val start: Int, val len: Int) {
        val data get() = start + 8
        val end get() = start + 8 + len
        val container get() = ver == 0xF
    }

    private class TextBlock(val type: Int, val text: String, val style: Rec?)

    private class ListEntry(val persistId: Int, val slideId: Int, val texts: List<TextBlock>)

    /** Paragraph and character formatting; null fields fall back to the master style. */
    private data class Pf(
        val bullet: Boolean? = null,
        val alignment: Alignment? = null,
    ) {
        fun over(base: Pf?) = if (base == null) this else Pf(bullet ?: base.bullet, alignment ?: base.alignment)
    }

    private data class Cf(
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val underline: Boolean? = null,
        val size: Float? = null,
        /** ARGB, or a negative scheme index - 1. */
        val color: Long? = null,
    ) {
        fun over(base: Cf?) = if (base == null) this else Cf(
            bold ?: base.bold, italic ?: base.italic, underline ?: base.underline, size ?: base.size, color ?: base.color,
        )
    }

    private class Parser(val doc: ByteArray, val pictures: ByteArray, val currentUser: ByteArray?) {
        val b = Bin(doc)
        val blips = ArrayList<Pair<ByteArray, String>?>()
        var mediaCount = 0

        fun rec(at: Int): Rec? {
            if (at < 0 || at + 8 > doc.size) return null
            val verInst = b.u16(at)
            val len = b.i32(at + 4)
            if (len < 0 || at + 8L + len > doc.size) return null
            return Rec(b.u16(at + 2), verInst shr 4, verInst and 0xF, at, len)
        }

        fun children(r: Rec): List<Rec> {
            val out = ArrayList<Rec>()
            var p = r.data
            while (p + 8 <= r.end) {
                val c = rec(p) ?: break
                if (c.end > r.end) break
                out += c
                p = c.end
            }
            return out
        }

        fun Rec.child(type: Int, instance: Int? = null) = children(this).firstOrNull { it.type == type && (instance == null || it.instance == instance) }
        fun Rec.descendant(type: Int): Rec? {
            for (c in children(this)) {
                if (c.type == type) return c
                if (c.container) c.descendant(type)?.let { return it }
            }
            return null
        }

        /** Persist id to stream offset, following every incremental save, newest last. */
        fun persistDirectory(): Pair<Map<Int, Int>, Int>? {
            val cu = currentUser ?: return null
            val cub = Bin(cu)
            var off = cub.i32(16)
            val edits = ArrayList<Rec>()
            val seen = HashSet<Int>()
            while (seen.add(off)) {
                val r = rec(off)?.takeIf { it.type == USER_EDIT } ?: break
                edits += r
                if (r.len >= 0x20) throw PasswordProtected()
                off = b.i32(r.data + 8)
                if (off <= 0) break
            }
            if (edits.isEmpty()) return null
            val map = HashMap<Int, Int>()
            for (e in edits.asReversed()) {
                val dir = rec(b.i32(e.data + 12))?.takeIf { it.type == PERSIST_DIRECTORY } ?: continue
                var p = dir.data
                while (p + 4 <= dir.end) {
                    val v = b.i32(p)
                    val id = v and 0xFFFFF
                    val count = (v ushr 20) and 0xFFF
                    for (k in 0 until count) map[id + k] = b.i32(p + 4 + 4 * k)
                    p += 4 + 4 * count
                }
            }
            return map to b.i32(edits.first().data + 16)
        }

        fun slideList(document: Rec, instance: Int): List<ListEntry> {
            val list = document.child(SLIDE_LIST, instance) ?: return emptyList()
            val out = ArrayList<ListEntry>()
            var persist = -1
            var slideId = 0
            var texts = ArrayList<TextBlock>()
            var header = -1
            var chars: String? = null
            fun flushText() {
                if (header >= 0) texts += TextBlock(header, chars.orEmpty(), null)
                header = -1; chars = null
            }
            for (c in children(list)) {
                when (c.type) {
                    SLIDE_PERSIST -> {
                        flushText()
                        if (persist >= 0) out += ListEntry(persist, slideId, texts)
                        persist = b.i32(c.data)
                        slideId = b.i32(c.data + 12)
                        texts = ArrayList()
                    }
                    TEXT_HEADER -> { flushText(); header = b.i32(c.data) }
                    TEXT_CHARS, TEXT_BYTES -> chars = text(c)
                    STYLE_TEXT_PROP -> if (header >= 0) {
                        texts += TextBlock(header, chars.orEmpty(), c)
                        header = -1; chars = null
                    }
                }
            }
            flushText()
            if (persist >= 0) out += ListEntry(persist, slideId, texts)
            return out
        }

        fun text(r: Rec): String =
            if (r.type == TEXT_CHARS) String(doc, r.data, r.len and 1.inv(), Charsets.UTF_16LE)
            else String(doc, r.data, r.len, Charsets.ISO_8859_1)

        // ---- Pictures

        fun readBlips(document: Rec) {
            val store = document.child(DRAWING_GROUP)?.child(DGG)?.child(BSTORE) ?: return
            for (fbse in children(store).filter { it.type == FBSE }) {
                blips += runCatching { blipOf(fbse) }.getOrNull()
            }
        }

        fun blipOf(fbse: Rec): Pair<ByteArray, String>? {
            val size = b.i32(fbse.data + 20)
            val delay = b.i32(fbse.data + 28)
            val nameLen = b.u8(fbse.data + 33)
            val (bytes, at) = if (fbse.len > 36 + nameLen) doc to fbse.data + 36 + nameLen
            else if (delay >= 0 && delay + 8 <= pictures.size && size > 0) pictures to delay
            else return null
            val pb = Bin(bytes)
            val inst = pb.u16(at) shr 4
            val len = pb.i32(at + 4)
            val uids = if (inst in setOf(0x46B, 0x6E3, 0x6E1, 0x7A9, 0x6E5)) 2 else 1
            val start = at + 8 + 16 * uids + 1
            val end = (at + 8L + len).coerceAtMost(bytes.size.toLong()).toInt()
            if (start >= end) return null
            val data = bytes.copyOfRange(start, end)
            mediaCount++
            return when (inst) {
                0x46A, 0x46B, 0x6E2, 0x6E3 -> data to "ppt/media/image$mediaCount.jpeg"
                0x6E0, 0x6E1 -> data to "ppt/media/image$mediaCount.png"
                0x7A8, 0x7A9 -> bmp(data) to "ppt/media/image$mediaCount.bmp"
                else -> null
            }
        }

        /** A DIB with the BMP file header it lacks, so image decoders accept it. */
        fun bmp(dib: ByteArray): ByteArray {
            val d = Bin(dib)
            val headerSize = d.i32(0)
            val bits = d.u16(14)
            val used = d.i32(32)
            val palette = if (used > 0) used * 4 else if (bits in 1..8) (1 shl bits) * 4 else 0
            val masks = if (headerSize == 40 && d.i32(16) == 3) 12 else 0
            val offset = 14 + headerSize + palette + masks
            val total = 14 + dib.size
            val head = byteArrayOf(
                'B'.code.toByte(), 'M'.code.toByte(),
                total.toByte(), (total shr 8).toByte(), (total shr 16).toByte(), (total shr 24).toByte(), 0, 0, 0, 0,
                offset.toByte(), (offset shr 8).toByte(), (offset shr 16).toByte(), (offset shr 24).toByte(),
            )
            return head + dib
        }

        // ---- Colours and styles

        fun schemeOf(container: Rec?): List<Long>? {
            val s = container?.child(COLOR_SCHEME, 1) ?: return null
            return (0 until 8).map { i -> rgb(b.u8(s.data + i * 4), b.u8(s.data + i * 4 + 1), b.u8(s.data + i * 4 + 2)) }
        }

        fun rgb(r: Int, g: Int, bl: Int): Long = 0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or bl.toLong()

        /** An OfficeArtCOLORREF; scheme colours resolve through [scheme]. */
        fun artColor(v: Int, scheme: List<Long>): Long? {
            val flags = (v ushr 24) and 0xFF
            val r = v and 0xFF
            return when {
                flags and 0x08 != 0 -> scheme.getOrNull(r)
                flags and 0x10 != 0 -> null
                else -> rgb(r, (v shr 8) and 0xFF, (v shr 16) and 0xFF)
            }
        }

        fun readPf(at: Int): Pair<Pf, Int> {
            val masks = b.i32(at)
            var p = at + 4
            var bullet: Boolean? = null
            var alignment: Alignment? = null
            if (masks and 0xF != 0) {
                val flags = b.u16(p); p += 2
                if (masks and 1 != 0) bullet = flags and 1 != 0
            }
            if (masks and (1 shl 7) != 0) p += 2
            if (masks and (1 shl 4) != 0) p += 2
            if (masks and (1 shl 6) != 0) p += 2
            if (masks and (1 shl 5) != 0) p += 4
            if (masks and (1 shl 11) != 0) {
                alignment = when (b.u16(p)) { 1 -> Alignment.CENTER; 2 -> Alignment.END; 3 -> Alignment.JUSTIFY; else -> Alignment.START }
                p += 2
            }
            for (bit in listOf(12, 13, 14, 8, 10, 15)) if (masks and (1 shl bit) != 0) p += 2
            if (masks and (1 shl 20) != 0) { val n = b.u16(p); p += 2 + 4 * n }
            if (masks and (1 shl 16) != 0) p += 2
            if (masks and (7 shl 17) != 0) p += 2
            if (masks and (1 shl 21) != 0) p += 2
            return Pf(bullet, alignment) to p
        }

        fun readCf(at: Int): Pair<Cf, Int> {
            val masks = b.i32(at)
            var p = at + 4
            var bold: Boolean? = null
            var italic: Boolean? = null
            var underline: Boolean? = null
            var size: Float? = null
            var color: Long? = null
            if (masks and 0xFFFF != 0) {
                val style = b.u16(p); p += 2
                if (masks and 1 != 0) bold = style and 1 != 0
                if (masks and 2 != 0) italic = style and 2 != 0
                if (masks and 4 != 0) underline = style and 4 != 0
            }
            for (bit in listOf(16, 21, 22, 23)) if (masks and (1 shl bit) != 0) p += 2
            if (masks and (1 shl 17) != 0) { size = b.u16(p).toFloat().takeIf { it in 1f..4000f }; p += 2 }
            if (masks and (1 shl 18) != 0) {
                val index = b.u8(p + 3)
                color = when (index) {
                    0xFE -> rgb(b.u8(p), b.u8(p + 1), b.u8(p + 2))
                    in 0..7 -> -(index + 1).toLong()
                    else -> null
                }
                p += 4
            }
            if (masks and (1 shl 19) != 0) p += 2
            return Cf(bold, italic, underline, size, color) to p
        }

        /** Default formatting per text type and indent level, from the master's TxMasterStyleAtoms. */
        val masterStyles = HashMap<Int, List<Pair<Pf, Cf>>>()

        fun readMasterStyles(master: Rec) {
            for (a in children(master).filter { it.type == TX_MASTER_STYLE }) runCatching {
                val levels = b.u16(a.data).coerceAtMost(5)
                var p = a.data + 2
                val list = ArrayList<Pair<Pf, Cf>>()
                repeat(levels) {
                    if (a.instance >= 5) p += 2
                    val (pf, afterPf) = readPf(p)
                    val (cf, afterCf) = readCf(afterPf)
                    p = afterCf
                    list += pf to cf
                }
                masterStyles[a.instance] = list
            }
        }

        fun masterStyle(type: Int, level: Int): Pair<Pf, Cf> {
            fun at(t: Int) = masterStyles[t]?.let { it.getOrNull(level) ?: it.lastOrNull() }
            val base = when (type) { 6 -> at(0); 5, 7, 8 -> at(1); else -> null }
            val own = at(type)
            val pf = (own?.first ?: Pf()).over(base?.first)
            val cf = (own?.second ?: Cf()).over(base?.second)
            return pf to cf
        }

        fun paragraphs(block: TextBlock, scheme: List<Long>): List<SlideParagraph> {
            val text = block.text
            class Run(val count: Int, val level: Int, val pf: Pf?, val cf: Cf?)
            val pfRuns = ArrayList<Run>()
            val cfRuns = ArrayList<Run>()
            block.style?.let { st ->
                runCatching {
                    var p = st.data
                    var covered = 0
                    while (covered <= text.length && p + 6 <= st.end) {
                        val count = b.i32(p)
                        val level = b.u16(p + 4)
                        val (pf, next) = readPf(p + 6)
                        pfRuns += Run(count, level.coerceIn(0, 4), pf, null)
                        covered += count.coerceAtLeast(1)
                        p = next
                    }
                    covered = 0
                    while (covered <= text.length && p + 4 <= st.end) {
                        val count = b.i32(p)
                        val (cf, next) = readCf(p + 4)
                        cfRuns += Run(count, 0, null, cf)
                        covered += count.coerceAtLeast(1)
                        p = next
                    }
                }
            }
            fun <T> lookup(runs: List<Run>, index: Int, pick: (Run) -> T): T? {
                var start = 0
                for (r in runs) {
                    if (index < start + r.count) return pick(r)
                    start += r.count
                }
                return runs.lastOrNull()?.let(pick)
            }
            fun cfBoundaries(from: Int, to: Int): List<Int> {
                val cuts = sortedSetOf(from, to)
                var start = 0
                for (r in cfRuns) { start += r.count; if (start in (from + 1) until to) cuts += start }
                return cuts.toList()
            }
            val out = ArrayList<SlideParagraph>()
            var start = 0
            for (line in text.split('\r')) {
                val end = start + line.length
                val level = lookup(pfRuns, start) { it.level } ?: 0
                val (masterPf, masterCf) = masterStyle(block.type, level)
                val pf = (lookup(pfRuns, start) { it.pf } ?: Pf()).over(masterPf)
                val runs = ArrayList<SlideRun>()
                val cuts = cfBoundaries(start, end)
                for (i in 0 until cuts.size - 1) {
                    val a = cuts[i]
                    val z = cuts[i + 1]
                    if (z <= a) continue
                    val cf = (lookup(cfRuns, a) { it.cf } ?: Cf()).over(masterCf)
                    runs += SlideRun(
                        text = text.substring(a, z).replace('\u000B', '\n').replace('\u0000', ' '),
                        bold = cf.bold == true,
                        italic = cf.italic == true,
                        underline = cf.underline == true,
                        sizePt = cf.size ?: defaultSize(block.type, level),
                        color = cf.color?.let { if (it < 0) scheme.getOrNull((-it - 1).toInt()) else it }
                            ?: scheme.getOrNull(if (block.type == 0 || block.type == 6) 3 else 1),
                    )
                }
                if (runs.isEmpty()) runs += SlideRun("", sizePt = masterCf.size ?: defaultSize(block.type, level))
                val bodyLike = block.type in setOf(1, 7, 8)
                val marked = (pf.bullet ?: bodyLike) && line.isNotBlank()
                out += SlideParagraph(runs, level, if (marked) runs[0].copy(text = "•", underline = false) else null, pf.alignment ?: Alignment.START, listLook(level, marked))
                start = end + 1
            }
            return out
        }

        fun defaultSize(type: Int, level: Int): Float = when (type) {
            0, 6 -> 44f
            1, 7, 8 -> listOf(32f, 28f, 24f, 20f, 20f)[level.coerceIn(0, 4)]
            5 -> 32f
            2 -> 12f
            else -> 18f
        }

        // ---- Shapes

        class Ctx(val scheme: List<Long>, val outline: List<TextBlock>, val skipPlaceholders: Boolean)

        class Shape(val frame: Frame?, val shape: SlideShape?, val placeholder: Int, val textType: Int, val text: List<SlideParagraph>, val background: Long?)

        fun drawingShapes(container: Rec, ctx: Ctx, out: MutableList<Shape>) {
            val dg = container.child(DRAWING)?.child(DG) ?: return
            for (c in children(dg)) when (c.type) {
                SPGR -> group(c, ctx, out, null)
                SP -> shape(c, ctx, null)?.let(out::add)
            }
        }

        /** [map] turns a child anchor of this group into slide master units. */
        fun group(spgr: Rec, ctx: Ctx, out: MutableList<Shape>, map: ((IntArray) -> IntArray)?) {
            val items = children(spgr)
            var childMap: ((IntArray) -> IntArray)? = map
            items.firstOrNull()?.takeIf { it.type == SP }?.let { self ->
                val fspgr = self.child(FSPGR)
                val anchor = anchorOf(self, map)
                if (fspgr != null && anchor != null) {
                    val f = IntArray(4) { b.i32(fspgr.data + it * 4) }
                    val fw = (f[2] - f[0]).takeIf { it != 0 } ?: 1
                    val fh = (f[3] - f[1]).takeIf { it != 0 } ?: 1
                    childMap = { r ->
                        intArrayOf(
                            anchor[0] + ((r[0] - f[0]).toLong() * (anchor[2] - anchor[0]) / fw).toInt(),
                            anchor[1] + ((r[1] - f[1]).toLong() * (anchor[3] - anchor[1]) / fh).toInt(),
                            anchor[0] + ((r[2] - f[0]).toLong() * (anchor[2] - anchor[0]) / fw).toInt(),
                            anchor[1] + ((r[3] - f[1]).toLong() * (anchor[3] - anchor[1]) / fh).toInt(),
                        )
                    }
                }
            }
            for ((i, c) in items.withIndex()) when {
                c.type == SPGR -> group(c, ctx, out, childMap)
                c.type == SP && i > 0 -> shape(c, ctx, childMap)?.let(out::add)
            }
        }

        /** Left, top, right, bottom in master units. */
        fun anchorOf(sp: Rec, map: ((IntArray) -> IntArray)?): IntArray? {
            sp.child(CHILD_ANCHOR)?.let { a ->
                val r = IntArray(4) { b.i32(a.data + it * 4) }
                return map?.invoke(r) ?: r
            }
            val a = sp.child(CLIENT_ANCHOR) ?: return null
            return if (a.len >= 16) intArrayOf(b.i32(a.data + 4), b.i32(a.data), b.i32(a.data + 8), b.i32(a.data + 12))
            else intArrayOf(b.i16(a.data + 2), b.i16(a.data), b.i16(a.data + 4), b.i16(a.data + 6))
        }

        fun props(sp: Rec): Map<Int, Int> {
            val out = HashMap<Int, Int>()
            for (opt in children(sp).filter { it.type == FOPT || it.type == TERTIARY_FOPT }) {
                for (i in 0 until opt.instance) {
                    val at = opt.data + i * 6
                    if (at + 6 > opt.end) break
                    out[b.u16(at) and 0x3FFF] = b.i32(at + 2)
                }
            }
            return out
        }

        fun shape(sp: Rec, ctx: Ctx, map: ((IntArray) -> IntArray)?): Shape? {
            val fsp = sp.child(FSP) ?: return null
            val flags = b.i32(fsp.data + 4)
            if (flags and 0x8 != 0) return null
            val props = props(sp)
            val fill = fillOf(props, ctx.scheme)
            if (flags and 0x400 != 0) return Shape(null, null, 0, -1, emptyList(), fill)

            val placeholder = sp.child(CLIENT_DATA)?.child(PLACEHOLDER)?.let { b.u8(it.data + 4) } ?: 0
            if (ctx.skipPlaceholders && placeholder != 0) return null
            val anchor = anchorOf(sp, map) ?: return null
            val frame = Frame(emu(anchor[0]), emu(anchor[1]), emu(anchor[2] - anchor[0]).coerceAtLeast(0), emu(anchor[3] - anchor[1]).coerceAtLeast(0))

            var block: TextBlock? = null
            sp.child(TEXTBOX)?.let { tb ->
                var type = 4
                var chars: String? = null
                var style: Rec? = null
                for (c in children(tb)) when (c.type) {
                    TEXT_HEADER -> type = b.i32(c.data)
                    TEXT_CHARS, TEXT_BYTES -> chars = text(c)
                    STYLE_TEXT_PROP -> style = c
                    OUTLINE_TEXT_REF -> ctx.outline.getOrNull(b.i32(c.data))?.let { block = it }
                }
                if (block == null && chars != null) block = TextBlock(type, chars!!, style)
            }
            val paragraphs = block?.let { runCatching { paragraphs(it, ctx.scheme) }.getOrNull() }.orEmpty()
            val textType = block?.type ?: -1
            val pib = props[0x0104] ?: props[0x0186]?.takeIf { props[0x0180] == 3 }
            val shapeType = fsp.instance
            val result: SlideShape? = when {
                paragraphs.any { p -> p.runs.any { it.text.isNotBlank() } } -> SlideShape.TextBox(
                    frame, paragraphs, ShapeLook(fill = fill?.let { Fill.Solid(it) }),
                    isTitle = textType == 0 || textType == 6 || placeholder in setOf(0x0D, 0x0F, 0x11, 0x01, 0x03),
                    place = TextPlace(anchor = if (textType == 0 || textType == 6) 1 else 0, shrinks = true),
                )
                pib != null && (shapeType == 75 || props[0x0104] != null) -> blips.getOrNull(pib - 1)?.let { (bytes, path) ->
                    SlideShape.Picture(frame, bytes, path)
                }
                fill != null -> SlideShape.Figure(frame, ShapeLook(fill = Fill.Solid(fill)))
                else -> null
            }
            return Shape(frame, result, placeholder, textType, paragraphs, null)
        }

        fun fillOf(props: Map<Int, Int>, scheme: List<Long>): Long? {
            val bools = props[0x01BF]
            val filled = if (bools != null && bools and 0x100000 != 0) bools and 0x10 != 0 else props.containsKey(0x0181)
            if (!filled) return null
            val type = props[0x0180] ?: 0
            if (type != 0) return null
            val c = props[0x0181] ?: return scheme.getOrNull(4)
            val opacity = props[0x0182]
            if (opacity != null && opacity < 0x8000) return null
            return artColor(c, scheme)
        }

        // ---- Assembly

        fun presentation(): Presentation {
            val (persist, docRef) = persistDirectory() ?: return fallback()
            val document = persist[docRef]?.let(::rec)?.takeIf { it.type == DOCUMENT } ?: return fallback()
            val atom = document.child(DOCUMENT_ATOM)
            val width = atom?.let { emu(b.i32(it.data)) }?.takeIf { it > 0 } ?: 9144000L
            val height = atom?.let { emu(b.i32(it.data + 4)) }?.takeIf { it > 0 } ?: 6858000L
            readBlips(document)
            val masters = slideList(document, 1)
            val notes = slideList(document, 2)
            masters.firstNotNullOfOrNull { m -> persist[m.persistId]?.let(::rec)?.takeIf { it.type == MAIN_MASTER } }?.let(::readMasterStyles)

            val slides = slideList(document, 0).mapIndexedNotNull { i, entry ->
                val container = persist[entry.persistId]?.let(::rec)?.takeIf { it.type == SLIDE } ?: return@mapIndexedNotNull null
                runCatching { slide(container, entry.texts, persist, masters, notes, i) }.getOrNull()
            }
            return Presentation(width, height, slides)
        }

        fun slide(container: Rec, texts: List<TextBlock>, persist: Map<Int, Int>, masters: List<ListEntry>, notes: List<ListEntry>, index: Int): Slide {
            val atom = container.child(SLIDE_ATOM)
            val masterId = atom?.let { b.i32(it.data + 12) } ?: 0
            val notesId = atom?.let { b.i32(it.data + 16) } ?: 0
            val slideFlags = atom?.let { b.u16(it.data + 20) } ?: 0x7
            val master = masters.firstOrNull { it.slideId == masterId }?.let { persist[it.persistId] }?.let(::rec)
            val masterScheme = schemeOf(master)
            val scheme = (if (slideFlags and 0x2 == 0) schemeOf(container) else null) ?: masterScheme ?: DEFAULT_SCHEME

            val shapes = ArrayList<Shape>()
            if (master != null && slideFlags and 0x1 != 0) {
                drawingShapes(master, Ctx(scheme, emptyList(), skipPlaceholders = true), shapes)
            }
            val masterBackground = shapes.firstNotNullOfOrNull { it.background }
            val own = ArrayList<Shape>()
            drawingShapes(container, Ctx(scheme, texts, skipPlaceholders = false), own)
            val ownBackground = own.firstNotNullOfOrNull { it.background }
            val background = (if (slideFlags and 0x4 == 0) ownBackground else null) ?: masterBackground ?: scheme[0]

            val note = notes.firstOrNull { it.slideId == notesId }?.let { n ->
                val nc = persist[n.persistId]?.let(::rec)?.takeIf { it.type == NOTES } ?: return@let null
                val list = ArrayList<Shape>()
                drawingShapes(nc, Ctx(scheme, n.texts, skipPlaceholders = false), list)
                list.filter { it.textType == 2 || it.placeholder == 0x0C }
                    .joinToString("\n") { s -> s.text.joinToString("\n") { p -> p.runs.joinToString("") { it.text } } }
            }.orEmpty()
            val all = shapes.mapNotNull { it.shape } + own.mapNotNull { it.shape }
            return Slide(all, Fill.Solid(background), note.trim(), "ppt/slides/slide${index + 1}.xml")
        }

        /** Without a usable persist directory: every slide container in stream order, text only. */
        fun fallback(): Presentation {
            val slides = ArrayList<Slide>()
            var p = 0
            while (p + 8 <= doc.size) {
                val r = rec(p) ?: break
                if (r.type == SLIDE) runCatching {
                    val list = ArrayList<Shape>()
                    drawingShapes(r, Ctx(DEFAULT_SCHEME, emptyList(), skipPlaceholders = false), list)
                    slides += Slide(list.mapNotNull { it.shape }, Fill.Solid(DEFAULT_SCHEME[0]), "", "ppt/slides/slide${slides.size + 1}.xml")
                }
                p = r.end
            }
            if (slides.isEmpty()) throw IllegalArgumentException("No slides found")
            return Presentation(9144000L, 6858000L, slides)
        }
    }

    private val DEFAULT_SCHEME = listOf(
        0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFF000000, 0xFFBBE0E3, 0xFF333399, 0xFF009999, 0xFF99CC00,
    )
}
