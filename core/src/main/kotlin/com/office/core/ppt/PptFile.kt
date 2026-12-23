package com.office.core.ppt

import com.office.core.drawing.Fill
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.TextWarp
import com.office.core.ole.ArtForms
import com.office.core.ole.ArtLook
import com.office.core.ole.ArtProps
import com.office.core.ole.Bin
import com.office.core.ole.BlipStore
import com.office.core.ole.Blips
import com.office.core.ole.Rec
import com.office.core.pptx.Frame
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.SlideShape
import com.office.core.pptx.SlideSign
import com.office.core.pptx.TextPlace
import com.office.core.text.Alignment
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToLong

/** The parts of a PowerPoint 97-2003 file and what they become. */
internal class PptFile(private val stream: ByteArray, pictures: ByteArray?, currentUser: ByteArray?) {
    private val b = Bin(stream)
    private val places = HashMap<Int, Int>()
    private val document: Rec
    private val environment: Rec?
    private val blips: BlipStore
    private val text: PptTextReader
    private val firstNumber: Int

    /** What newer versions added to the texts of slides, by the slide and the kind of text. */
    private val extras = HashMap<Pair<Int, Int>, ArrayList<Rec>>()

    private class Entry(val place: Int, val id: Int, val texts: List<PptText>)

    init {
        document = open(currentUser) ?: throw IllegalArgumentException("No presentation in this file")
        environment = document.child(0x03F2)
        val drawing = document.child(0x040B)?.child(0xF000)
        blips = BlipStore(drawing?.child(0xF001)?.children.orEmpty(), pictures, "ppt/media")
        val fonts = ArrayList<String?>()
        for (f in environment?.child(0x07D5)?.all(0x0FB7).orEmpty()) {
            while (fonts.size < f.instance) fonts += null
            fonts += f.wide(0, 64).substringBefore('\u0000').takeIf { it.isNotBlank() }
        }
        val added = document.child(0x07D0)?.all(PptStyles.TAGS).orEmpty().flatMap(PptStyles::added)
        val signs = added.filter { it.type == 0x07F8 }.flatMap { it.all(0x07F9) }.associateBy { it.instance }
        val shown = HashMap<Int, SlideSign?>()
        text = PptTextReader(fonts, addresses(), environment) { n ->
            shown.getOrPut(n) { signs[n]?.let { r -> Rec.at(b, r.data + 2, r.end) }?.let { runCatching { Blips.read(it) }.getOrNull() }?.let { (bytes, ending) -> SlideSign(bytes, "ppt/media/bullet$n.$ending") } }
        }
        firstNumber = document.child(ABOUT)?.u16(32) ?: 1
        for (list in added.filter { it.type == 0x0FAE }) {
            var whose: Pair<Int, Int>? = null
            for (r in list.children) if (r.type == 0x0FAF) whose = r.i32(0) to r.i32(4) else if (r.type == 0x0FAC) whose?.let { extras.getOrPut(it) { ArrayList() } += r }
        }
    }

    // --- finding the parts ------------------------------------------------------------------------------

    /** The file only grows when it is saved: the list of places at its end says which version of each part counts. */
    private fun open(currentUser: ByteArray?): Rec? {
        val edits = ArrayList<Rec>()
        val seen = HashSet<Int>()
        var at = currentUser?.let { Bin(it).i32(16) } ?: 0
        while (at > 0 && seen.add(at)) {
            val edit = Rec.at(b, at)?.takeIf { it.type == EDIT } ?: break
            edits += edit
            at = edit.i32(8)
        }
        if (edits.isEmpty()) edits += Rec.list(b, 0, stream.size).filter { it.type == EDIT }.asReversed()
        if (edits.any { it.size >= 32 && it.i32(28) != 0 }) throw PptReader.PasswordProtected()
        for (edit in edits.asReversed()) {
            val list = Rec.at(b, edit.i32(12))?.takeIf { it.type == PLACES } ?: continue
            var p = 0
            while (p + 4 <= list.size) {
                val head = list.i32(p)
                val n = head ushr 20
                for (k in 0 until n) if (p + 8 + 4 * k <= list.size) places[(head and 0xFFFFF) + k] = list.i32(p + 4 + 4 * k)
                p += 4 + 4 * n
            }
        }
        edits.firstOrNull()?.let { part(it.i32(16), DOCUMENT) }?.let { return it }
        // Without the list the last one in the file is the newest.
        val all = Rec.list(b, 0, stream.size)
        for (list in all.filter { it.type == PLACES }) for ((i, r) in all.filter { it.type == SLIDE || it.type == MASTER || it.type == NOTES }.withIndex()) places.putIfAbsent(i + 2, r.start)
        return all.lastOrNull { it.type == DOCUMENT }
    }

    private fun part(id: Int, vararg types: Int): Rec? = places[id]?.let { Rec.at(b, it) }?.takeIf { it.type in types }

    private fun entries(which: Int): List<Entry> {
        val out = ArrayList<Entry>()
        val inside = ArrayList<Rec>()
        var head: Rec? = null
        fun flush() {
            val h = head ?: return
            val id = h.i32(12)
            val texts = PptText.of(inside)
            for ((kind, all) in texts.groupBy { it.kind }) all.forEachIndexed { i, t -> t.extra = extras[id to kind]?.getOrNull(i) }
            out += Entry(h.i32(0), id, texts)
            inside.clear()
        }
        for (r in document.child(LIST, which)?.children.orEmpty()) if (r.type == 0x03F3) { flush(); head = r } else inside += r
        flush()
        return out
    }

    /** The addresses that links lead to, by their number. */
    private fun addresses(): Map<Int, String> = document.child(0x0409)?.all(0x0FD7).orEmpty().mapNotNull { l ->
        val address = l.child(0x0FBA, 1)?.wide()?.trim('\u0000', ' ').orEmpty()
        val spot = l.child(0x0FBA, 3)?.wide()?.trim('\u0000', ' ').orEmpty()
        val whole = if (address.isEmpty() || spot.isEmpty()) address else "$address#$spot"
        l.child(0x0FD3)?.i32(0)?.takeIf { whole.isNotEmpty() }?.let { it to whole }
    }.toMap()

    // --- masters ------------------------------------------------------------------------------------------

    /** A master of slides, or one of titles, which takes its styles from the other one. */
    private inner class Master(val part: Rec, val above: Master?) {
        val styles: PptStyles = above?.styles ?: PptStyles(part, environment)
        private val follows = part.child(ABOUT_SLIDE)?.u16(20) ?: 0
        val scheme: List<Long> = (if (above != null && follows and 2 != 0) above.scheme else scheme(part)) ?: above?.scheme ?: PLAIN
        private val drawing = part.child(DRAWING)?.child(0xF002)
        val background: Rec? = (if (above != null && follows and 4 != 0) above.background else null) ?: drawing?.child(SHAPE) ?: above?.background

        /** The properties of its shapes, for those of slides that stand in the same place. */
        val properties: Map<Int, ArtProps> by lazy {
            val out = HashMap<Int, ArtProps>(above?.properties.orEmpty())
            fun collect(r: Rec, deep: Int) {
                for (c in r.children) if (c.type == GROUP && deep < 30) collect(c, deep + 1) else if (c.type == SHAPE) c.child(0xF00A)?.let { s ->
                    val own = ArtProps.of(c.children)
                    val whole = own.over(own[0x0301]?.let { out[it] })
                    out[s.i32(0)] = whole
                    when (c.child(0xF011)?.child(0x0BC3)?.u8(4)) { 1, 3 -> title = title ?: whole; 2, 4 -> body = body ?: whole }
                }
            }
            drawing?.let { collect(it, 0) }
            out
        }
        private var title: ArtProps? = null
        private var body: ArtProps? = null

        /** What a shape of a slide takes over from here: from the one it names, or from the place for the same kind of text. */
        fun properties(shape: Int?, place: Int): ArtProps? = properties[shape ?: 0] ?: when (place) {
            0x0D, 0x0F, 0x11 -> title ?: above?.properties(null, place)
            0x0E, 0x10, 0x12 -> body ?: above?.properties(null, place)
            else -> null
        }
        private val drawn = HashMap<List<Long>, List<Drawn>>()

        /** Everything on it in the colours of a slide. The places for text are marked as such. */
        fun shapes(scheme: List<Long>): List<Drawn> = drawn.getOrPut(scheme) { Sheet(this, scheme, emptyList(), NO_FIELDS).shapes(part) }
    }

    private fun scheme(part: Rec): List<Long>? = part.child(0x07F0, 1)?.takeIf { it.size >= 32 }?.let { r -> List(8) { ArtLook.rgb(r.u8(it * 4), r.u8(it * 4 + 1), r.u8(it * 4 + 2)) } }

    // --- shapes ---------------------------------------------------------------------------------------------

    /** Something on a slide or master. [place] says for which kind of text or picture it stands, and [round] which footer it is in newer versions. */
    private class Drawn(val record: Rec, val frames: (Frame) -> Frame, val shapes: List<SlideShape>, val place: Int, val round: Int) {
        val kind: Int = record.child(0xF00D)?.child(0x0F9F)?.i32(0) ?: -1

        /** Whether something in its text is another on every slide. */
        val changes: Boolean = record.child(0xF00D)?.children.orEmpty().any { it.type in FIELDS }
    }

    /** Reads the shapes of one slide, master or page of notes. */
    private inner class Sheet(private val master: Master?, private val scheme: List<Long>, private val texts: List<PptText>, private val fields: PptFields) {
        private val art = ArtLook(blips) { scheme.getOrNull(it) }
        private val styles = master?.styles ?: PptStyles(null, environment)

        fun background(shape: Rec?): Fill? = shape?.let { art.fill(ArtProps.of(it.children)) }

        fun shapes(part: Rec): List<Drawn> {
            val out = ArrayList<Drawn>()
            for (r in part.child(DRAWING)?.child(0xF002)?.children.orEmpty()) if (r.type == GROUP) group(r, null, out, 0)
            return out
        }

        private fun group(r: Rec, around: ((Frame) -> Frame)?, out: MutableList<Drawn>, deep: Int) {
            val self = r.children.firstOrNull()?.takeIf { it.type == SHAPE }
            var inside = around ?: { it }
            val space = self?.child(0xF009)
            // The outermost group is the slide itself.
            if (deep > 0 && self != null && space != null) {
                val box = frame(IntArray(4) { space.i32(it * 4) }, 0, 0f)
                val place = place(self, ArtProps.of(self.children))
                if (place != null) inside = { f -> f.inside(place, box).let { around?.invoke(it) ?: it } }
            }
            for ((i, c) in r.children.withIndex()) when {
                c.type == GROUP && deep < 30 -> group(c, inside, out, deep + 1)
                c.type == SHAPE && !(i == 0 && space != null) -> shape(c, inside)?.let(out::add)
            }
        }

        /** Where a shape stands in the group around it. */
        private fun place(sp: Rec, p: ArtProps): Frame? {
            val flags = sp.child(0xF00A)?.i32(4) ?: 0
            sp.child(0xF00F)?.let { a -> return frame(IntArray(4) { a.i32(it * 4) }, flags, p.fixed(4) ?: 0f) }
            val a = sp.child(0xF010) ?: return null
            val box = if (a.size >= 16) intArrayOf(a.i32(4), a.i32(0), a.i32(8), a.i32(12)) else intArrayOf(a.i16(2), a.i16(0), a.i16(4), a.i16(6))
            return frame(box, flags, p.fixed(4) ?: 0f)
        }

        private fun frame(box: IntArray, flags: Int, turn: Float): Frame {
            val across = flags and 0x40 != 0
            val down = flags and 0x80 != 0
            var w = (box[2].toLong() - box[0]) * EMU
            var h = (box[3].toLong() - box[1]) * EMU
            val (mx, my) = box[0] * EMU + w / 2 to box[1] * EMU + h / 2
            // Shapes that lie on their side have the place of what one sees, not of what was turned.
            if (((turn.mod(360f) + 45) / 90).toInt() % 2 == 1) w = h.also { h = w }
            // They are turned first and mirrored then; newer files do it the other way round.
            val angle = (if (across != down) -turn else turn).mod(360f)
            return Frame((mx - w / 2).roundToLong(), (my - h / 2).roundToLong(), w.roundToLong().coerceAtLeast(0), h.roundToLong().coerceAtLeast(0), angle, across, down)
        }

        private fun shape(sp: Rec, inside: (Frame) -> Frame): Drawn? {
            val head = sp.child(0xF00A) ?: return null
            val flags = head.i32(4)
            if (flags and 0x8 != 0 || flags and 0x400 != 0) return null
            val client = sp.child(0xF011)
            val place = client?.child(0x0BC3)?.u8(4) ?: 0
            val round = client?.child(0x0420)?.u8(0) ?: 0
            val own = ArtProps.of(sp.children)
            val said = own.over(master?.properties(own[0x0301], place))
            val shapes = runCatching { drawn(sp, head.instance, said, place, inside) }.getOrDefault(emptyList())
            return if (shapes.isEmpty() && place == 0) null else Drawn(sp, inside, shapes, place, round)
        }

        /** A shape of the master once more, with what its fields are on this slide. */
        fun again(d: Drawn): List<SlideShape> = shape(d.record, d.frames)?.shapes.orEmpty()

        private fun text(sp: Rec): PptText? {
            val box = sp.child(0xF00D) ?: return null
            val at = box.child(0x0F9E)
            val t = (if (at != null) texts.getOrNull(at.i32(0)) else null) ?: PptText.of(box.children).firstOrNull() ?: return null
            if (t.ruler == null) t.ruler = box.child(0x0FA6)
            if (t.extra == null) t.extra = sp.child(0xF011)?.all(PptStyles.TAGS).orEmpty().flatMap(PptStyles::added).firstOrNull { it.type == 0x0FAC }
            return t
        }

        private fun drawn(sp: Rec, type: Int, p: ArtProps, place: Int, inside: (Frame) -> Frame): List<SlideShape> {
            val raw = place(sp, p) ?: return emptyList()
            val picture = p[0x0104]?.takeIf { it > 0 }?.let(blips::get)
            val line = ArtForms.isLine(type)
            val form = ArtForms.of(type, p, raw.width.toDouble(), raw.height.toDouble())
            val frame = inside(raw).let { if (form.upsideDown) it.copy(flipV = !it.flipV) else it }
            // Pictures have neither a ground nor a frame unless it is said of themselves.
            val bare = type == ArtForms.PICTURE
            val fill = if (line || bare && p.on(ArtLook.FILL_FLAGS, 0x10) != true) null else art.fill(p)
            val stroke = if (bare && p.on(ArtLook.LINE_FLAGS, 0x8) != true) null else art.stroke(p)
            val look = ShapeLook(form.geometry, fill, stroke, art.shadow(p))
            if (ArtForms.isWordArt(type)) return listOfNotNull(wordArt(type, p, frame, look))
            val out = ArrayList<SlideShape>()
            val t = text(sp)
            var paragraphs = t?.let { text.paragraphs(it, styles, scheme, fields) }.orEmpty()
            // Where there is nothing but text it is the text that throws the shadow.
            if (look.shadow != null && fill == null) paragraphs = paragraphs.map { q -> q.copy(runs = q.runs.map { if (it.shadow == null) it.copy(shadow = look.shadow) else it }) }
            val written = paragraphs.any { q -> q.runs.any { it.text.isNotBlank() } }
            if (picture != null) out += SlideShape.Picture(frame, picture.first, picture.second, look, art.cut(p), art.changes(p))
            if (written) out += SlideShape.TextBox(
                frame, paragraphs, if (picture != null) ShapeLook.NONE else look, isTitle = t!!.kind == 0 || t.kind == 6, place = place(p),
            ) else if (picture == null && look.visible) out += SlideShape.Figure(frame, look)
            return out
        }

        /** Text whose letters are painted the way other shapes are. */
        private fun wordArt(type: Int, p: ArtProps, frame: Frame, look: ShapeLook): SlideShape? {
            val words = p.text(0x00C0)?.takeIf { it.isNotBlank() } ?: return null
            fun flag(bit: Int) = p.on(0x00FF, bit) == true
            val size = p.fixed(0x00C3)?.takeIf { it > 0f } ?: 36f
            val run = SlideRun(
                "", bold = flag(0x20), italic = flag(0x10), underline = flag(0x8), strike = flag(0x1), smallCaps = flag(0x2), sizePt = size, color = look.fill?.main ?: 0xFF000000,
                font = p.text(0x00C5), spacingPt = ((p.fixed(0x00C4) ?: 1f) - 1f) * size / 2, shadow = look.shadow, fill = (look.fill ?: Fill.None).takeIf { it !is Fill.Solid }, outline = look.stroke,
            )
            val side = when (p[0x00C2] ?: 1) { 1 -> Alignment.CENTER; 2 -> Alignment.START; 3 -> Alignment.END; else -> Alignment.JUSTIFY }
            val lines = words.trimEnd().replace("\r\n", "\n").split('\r', '\n', '\u000B').map { SlideParagraph(listOf(run.copy(text = it)), alignment = side) }
            return SlideShape.TextBox(frame, lines, place = TextPlace(0f, 0f, 0f, 0f, wrap = false, warp = TextWarp.old(type, p[0x0147], p[0x0148])))
        }

        private fun place(p: ArtProps): TextPlace {
            fun inset(id: Int, plain: Int) = (p[id] ?: plain) / 12700f
            val anchor = p[0x0087] ?: 0
            val grows = p.on(0x00BF, 0x2) == true
            val turned = when (p[0x0088] ?: 0) { 1, 3, 5 -> 90f; 2 -> 270f; else -> 0f } + (p[0x0089] ?: 0).coerceIn(0, 3) * 90f
            return TextPlace(
                inset(0x0081, 91440), inset(0x0082, 45720), inset(0x0083, 91440), inset(0x0084, 45720),
                anchor = when (anchor) { 1, 4 -> 1; 2, 5, 7, 9 -> 2; else -> 0 }, centered = anchor in 3..5 || anchor == 8 || anchor == 9,
                wrap = p[0x0085] != 2, fitted = grows, turned = turned.mod(360f),
            )
        }
    }

    // --- slides -----------------------------------------------------------------------------------------------

    fun presentation(): Presentation {
        val about = document.child(ABOUT)
        val width = about?.i32(0)?.takeIf { it > 0 }?.let { (it * EMU).toLong() } ?: 9144000L
        val height = about?.i32(4)?.takeIf { it > 0 }?.let { (it * EMU).toLong() } ?: 6858000L
        val parts = entries(1).mapNotNull { e -> part(e.place, MASTER, SLIDE)?.let { e.id to it } }
        val masters = HashMap<Int, Master>()
        for ((id, r) in parts) if (r.type == MASTER) masters[id] = Master(r, null)
        for ((id, r) in parts) if (r.type == SLIDE) masters[id] = Master(r, r.child(ABOUT_SLIDE)?.i32(12)?.let(masters::get))
        val notes = entries(2).associateBy { it.id }
        val slides = entries(0).mapIndexedNotNull { i, e -> part(e.place, SLIDE)?.let { r -> slide(r, e, i, masters, notes) } }
        if (slides.isEmpty() && places.isEmpty()) throw IllegalArgumentException("No slides found")
        return Presentation(width, height, slides)
    }

    private fun slide(part: Rec, entry: Entry, index: Int, masters: Map<Int, Master>, notes: Map<Int, Entry>): Slide {
        val about = part.child(ABOUT_SLIDE)
        val follows = about?.u16(20) ?: 7
        val master = about?.i32(12)?.let(masters::get) ?: masters.values.firstOrNull()
        val scheme = (if (follows and 2 == 0) scheme(part) else null) ?: master?.scheme ?: scheme(part) ?: PLAIN
        val footers = part.child(FOOTERS, 0) ?: document.child(FOOTERS, 3)?.takeIf { about?.i32(0) != 0 || document.child(ABOUT)?.u8(37) == 0 }
        val fields = fields(firstNumber + index, footers)
        val sheet = Sheet(master, scheme, entry.texts, fields)
        val own = sheet.shapes(part)
        val behind = if (follows and 1 != 0) master?.shapes(scheme).orEmpty() else emptyList()

        // The date, the number and the footer stand on the master. Slides only say whether they show them.
        val shown = footers?.child(0x0FDA)?.i16(2) ?: 0
        val feet = behind.filter { d ->
            when (d.place) { 7 -> shown and 1 != 0; 8 -> shown and 8 != 0; 9 -> shown and 0x20 != 0; else -> false } && own.none { it.round == d.place }
        }.flatMap { d -> sheet.again(d) }

        val background = sheet.background(if (follows and 4 == 0) part.child(DRAWING)?.child(0xF002)?.child(SHAPE) else master?.background) ?: Fill.Solid(scheme[0])
        val note = about?.i32(16)?.let(notes::get)?.let { n ->
            part(n.place, NOTES)?.let { r ->
                Sheet(master, scheme, n.texts, fields).shapes(r).filter { it.place == 0x0C || it.place == 6 || it.kind == 2 }
                    .flatMap { d -> d.shapes.filterIsInstance<SlideShape.TextBox>() }.joinToString("\n") { it.text }
            }
        }.orEmpty()
        return Slide(
            feet + own.flatMap { it.shapes }, background, note.trim(), "ppt/slides/slide${index + 1}.xml", backdrop = behind.filter { it.place == 0 }.flatMap { if (it.changes) sheet.again(it) else it.shapes },
            hidden = (part.child(0x03F9)?.u16(10) ?: 0) and 4 != 0,
        )
    }

    private fun fields(number: Int, footers: Rec?): PptFields {
        fun words(which: Int) = footers?.child(0x0FBA, which)?.wide()?.trimEnd('\u0000').orEmpty()
        val atom = footers?.child(0x0FDA)
        val fixed = (atom?.i16(2) ?: 0) and 4 != 0 && (atom?.i16(2) ?: 0) and 2 == 0
        return PptFields(number, { r -> if (r.type == 0x0FF7) now(r.u8(4)) else if (r.type == 0x0FF8 && fixed) words(0) else now(atom?.i16(0) ?: 0) }, words(2), words(1))
    }

    private fun now(form: Int): String {
        val time = LocalDateTime.now()
        fun date(s: FormatStyle) = DateTimeFormatter.ofLocalizedDate(s).format(time)
        fun clock(s: FormatStyle) = DateTimeFormatter.ofLocalizedTime(s).format(time)
        return when (form) {
            1 -> date(FormatStyle.FULL)
            in 2..6 -> date(if (form < 4) FormatStyle.LONG else FormatStyle.MEDIUM)
            7, 8 -> date(FormatStyle.SHORT) + " " + clock(FormatStyle.SHORT)
            in 9..12 -> clock(FormatStyle.SHORT)
            else -> date(FormatStyle.SHORT)
        }
    }

    private companion object {
        const val DOCUMENT = 0x03E8
        const val ABOUT = 0x03E9
        const val SLIDE = 0x03EE
        const val ABOUT_SLIDE = 0x03EF
        const val NOTES = 0x03F0
        const val MASTER = 0x03F8
        const val DRAWING = 0x040C
        const val LIST = 0x0FF0
        const val EDIT = 0x0FF5
        const val FOOTERS = 0x0FD9
        const val PLACES = 0x1772
        const val GROUP = 0xF003
        const val SHAPE = 0xF004
        val FIELDS = setOf(0x0FD8, 0x0FF7, 0x0FF8, 0x0FF9, 0x0FFA, 0x1015)

        /** The file counts in 1/576 inch. */
        const val EMU = 914400.0 / 576

        val PLAIN = listOf(0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFF000000, 0xFFBBE0E3, 0xFF333399, 0xFF009999, 0xFF99CC00)
        val NO_FIELDS = PptFields(1, { "" }, "", "")
    }
}
