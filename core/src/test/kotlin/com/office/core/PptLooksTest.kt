package com.office.core

import com.office.core.drawing.Fill
import com.office.core.ppt.PptFile
import com.office.core.pptx.PptxReader
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.Presentation
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** How old presentations look: what comes from the master, how shapes are filled and placed, and what lists count. */
class PptLooksTest {

    // --- a small writer of old presentations -------------------------------------------------------

    private fun bytes(vararg parts: ByteArray) = ByteArrayOutputStream().apply { parts.forEach(::write) }.toByteArray()
    private fun u8(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun u16(vararg v: Int) = bytes(*v.map { u8(it and 0xFF, it shr 8 and 0xFF) }.toTypedArray())
    private fun i32(vararg v: Int) = bytes(*v.map { u8(it and 0xFF, it shr 8 and 0xFF, it shr 16 and 0xFF, it ushr 24) }.toTypedArray())
    private fun atom(type: Int, body: ByteArray, instance: Int = 0, version: Int = 0) = bytes(u16(instance shl 4 or version, type), i32(body.size), body)
    private fun box(type: Int, vararg inside: ByteArray, instance: Int = 0) = atom(type, bytes(*inside), instance, 0xF)
    private fun wide(s: String) = s.toByteArray(Charsets.UTF_16LE)

    private fun props(vararg p: Pair<Int, Int>, type: Int = 0xF00B) = atom(type, bytes(*p.map { (id, v) -> bytes(u16(id), i32(v)) }.toTypedArray()), p.size, 3)
    private fun anchor(left: Int, top: Int, right: Int, bottom: Int) = atom(0xF010, u16(top, left, right, bottom))
    private fun child(left: Int, top: Int, right: Int, bottom: Int) = atom(0xF00F, i32(left, top, right, bottom))
    private fun place(kind: Int) = box(0xF011, atom(0x0BC3, bytes(i32(0), u8(kind, 0, 0, 0))))
    private fun text(kind: Int, words: String, vararg more: ByteArray) = box(0xF00D, atom(0x0F9F, i32(kind)), atom(0x0FA0, wide(words)), *more)
    private fun shape(type: Int, id: Int, vararg inside: ByteArray, flags: Int = 0xA00) = box(0xF004, atom(0xF00A, i32(id, flags), type, 2), *inside)
    private fun drawing(background: ByteArray, vararg shapes: ByteArray) =
        box(0x040C, box(0xF002, box(0xF003, shape(0, 1, atom(0xF009, i32(0, 0, 0, 0), 0, 1), flags = 5), *shapes), background))

    private fun background(vararg p: Pair<Int, Int>) = shape(1, 2, props(*p), flags = 0xC00)
    private val scheme = atom(0x07F0, i32(0xFFFFFF, 0x000000, 0x808080, 0x0000C0, 0xE3E0BB, 0x993333, 0x00FF00, 0x00CC99), 1)

    /** A style that says how high, and in which colour of the scheme, the letters of all levels are. */
    private fun style(kind: Int, size: Int, color: Int, align: Int = 0) =
        atom(0x0FA3, bytes(u16(1), i32(0x0800), u16(align), i32(0x00060000), u16(size), i32(color shl 24)), kind)

    private fun slideAtom(master: Int, follows: Int = 7, geometry: Int = 1) = atom(0x03EF, bytes(i32(geometry), ByteArray(8), i32(master, 0), u16(follows, 0)), 0, 2)
    private fun persist(place: Int, id: Int) = atom(0x03F3, i32(place, 0, 0, id, 0))
    private fun footers(flags: Int, words: String? = null, instance: Int = 0) =
        box(0x0FD9, *listOfNotNull(atom(0x0FDA, u16(1, flags)), words?.let { atom(0x0FBA, wide(it), 2) }).toTypedArray(), instance = instance)

    /** Puts the parts one behind the other, with the list of where each of them is. */
    private fun read(document: (List<Int>) -> ByteArray, vararg parts: ByteArray): Presentation {
        val out = ByteArrayOutputStream()
        val at = ArrayList<Int>()
        val doc = document(parts.indices.map { it + 2 })
        for (p in listOf(doc) + parts) { at += out.size(); out.write(p) }
        val list = out.size()
        out.write(atom(0x1772, bytes(i32(at.size shl 20 or 1), i32(*at.toIntArray()))))
        val edit = out.size()
        out.write(atom(0x0FF5, i32(0, 0, 0, list, 1, 0, 0)))
        return PptFile(out.toByteArray(), null, i32(0, 0, 0, 0, edit)).presentation()
    }

    private fun document(ids: List<Int>, slides: Int, first: Int = 1, vararg more: ByteArray) = box(
        0x03E8,
        atom(0x03E9, bytes(i32(5760, 4320), ByteArray(24), u16(first, 0), u8(0, 1, 0, 0)), 0, 1),
        box(0x03F2, box(0x07D5, atom(0x0FB7, wide("Arial").copyOf(68), 0), atom(0x0FB7, wide("Wingdings").copyOf(68), 1)), style(4, 18, 1)),
        box(0x0FF0, persist(ids[0], 100), instance = 1),
        box(0x0FF0, *(1..slides).flatMap { listOf(persist(ids[it], 256 + it)) }.toTypedArray(), instance = 0),
        *more,
    )

    private fun master(vararg shapes: ByteArray, back: ByteArray = background(0x0181 to 0x08000000, 0x01BF to 0x00100010)) =
        box(0x03F8, slideAtom(0, 0), style(0, 44, 3, 1), style(1, 32, 1), scheme, drawing(back, *shapes))

    private fun Presentation.boxes(slide: Int) = slides[slide].shapes.filterIsInstance<SlideShape.TextBox>()

    /** The same after the way through a new file, which is how the app opens them. */
    private fun Presentation.converted() = PptxReader.read(ZipPackage.read(PptxSlides.fromPresentation(this)))

    // --- tests ------------------------------------------------------------------------------------

    @Test
    fun placesOfTheMasterCountForTheSlide() {
        val pres = read(
            { ids -> document(ids, 2) },
            master(
                shape(1, 1026, anchor(288, 173, 5472, 893), place(1), props(0x0087 to 1, 0x01BF to 0x00100000, 0x01FF to 0x00080000), text(0, "Title")),
                shape(1, 1027, anchor(288, 1008, 5472, 3859), place(2), props(0x0081 to 0, 0x01BF to 0x00100000, 0x01FF to 0x00080000), text(1, "Body")),
                shape(1, 1030, anchor(0, 4000, 5760, 4100), props(0x0181 to 0x08000005, 0x01BF to 0x00100010, 0x01FF to 0x00080000)),
                back = background(0x0180 to 7, 0x0181 to 0x000000FF, 0x0183 to 0x0000FF00, 0x018B to (90 shl 16), 0x01BF to 0x00100010),
            ),
            box(0x03EE, slideAtom(100), scheme, drawing(background(0x01BF to 0x00100000), shape(1, 2050, anchor(288, 173, 5472, 893), place(0x0D), props(0x0301 to 1026), text(0, "Hello")))),
            // Follows neither the shapes nor the background of its master.
            box(
                0x03EE, slideAtom(100, follows = 0), scheme,
                drawing(background(0x0181 to 0x0000FFFF, 0x01BF to 0x00100010), shape(1, 3074, anchor(288, 1008, 5472, 3859), place(0x0E), text(1, "Words"))),
            ),
        )
        val title = pres.boxes(0).single()
        assertTrue(title.isTitle)
        assertEquals("in the middle, as on the master", 1, title.place.anchor)
        assertNull("the master has no ground there", title.look.fill)
        assertNull(title.look.stroke)
        assertEquals(44f, title.paragraphs[0].runs[0].sizePt!!, 0.01f)
        assertEquals("the fourth colour of the scheme", 0xFFC00000, title.paragraphs[0].runs[0].color)
        assertEquals(Alignment.CENTER, title.paragraphs[0].alignment)
        assertTrue(pres.slides[0].background.toString(), pres.slides[0].background is Fill.Gradient)
        assertEquals("the line at the bottom", 0xFF333399, (pres.slides[0].backdrop.single() as SlideShape.Figure).look.fill!!.main)

        val body = pres.boxes(1).single()
        assertEquals("has no shape on the master to follow, but its kind of place", 0f, body.place.left, 0.01f)
        assertEquals(32f, body.paragraphs[0].runs[0].sizePt!!, 0.01f)
        assertEquals(Fill.Solid(0xFFFFFF00), pres.slides[1].background)
        assertEquals(emptyList<SlideShape>(), pres.slides[1].backdrop)
    }

    @Test
    fun yesAndNoSaidInTwoPlacesAreTakenTogether() {
        val pres = read(
            { ids -> document(ids, 1) }, master(),
            box(
                0x03EE, slideAtom(100), scheme,
                drawing(
                    background(0x01BF to 0x00100000),
                    shape(1, 2051, anchor(100, 100, 500, 400), props(0x0181 to 0x00FF0000, 0x01BF to 0x00100010), props(0x01BF to 0x00600020, type = 0xF122)),
                    // Nothing is said about its ground and its line, so it has what the format gives to all shapes.
                    shape(1, 2052, anchor(600, 100, 900, 400)),
                    // A picture without a picture has neither of them.
                    shape(75, 2053, anchor(1000, 100, 1400, 400)),
                ),
            ),
        )
        val shapes = pres.slides[0].shapes.map { it as SlideShape.Figure }
        assertEquals(listOf(Fill.Solid(0xFF0000FF), Fill.Solid(0xFFFFFFFF)), shapes.map { it.look.fill })
        assertEquals(0xFF000000, shapes[1].look.stroke!!.color)
    }

    @Test
    fun numbersAndFootersShowWhereTheyAreAskedFor() {
        val feet = arrayOf(
            shape(1, 1029, anchor(1968, 3934, 3792, 4234), place(9), text(4, "*", atom(0x0FFA, i32(0)))),
            shape(1, 1030, anchor(4128, 3934, 5472, 4234), place(8), text(4, "*", atom(0x0FD8, i32(0)))),
            shape(202, 1031, anchor(100, 3934, 900, 4234), text(4, "Page *", atom(0x0FD8, i32(5)))),
        )
        val empty = drawing(background(0x01BF to 0x00100000))
        val pres = read(
            { ids -> document(ids, 3, 7, footers(0x28, "Yearly report", 3)) }, master(*feet),
            // A slide for the title comes without them.
            box(0x03EE, slideAtom(100, geometry = 0), scheme, empty),
            box(0x03EE, slideAtom(100), scheme, empty),
            box(0x03EE, slideAtom(100), footers(0x20, "Only here"), scheme, empty),
        )
        fun texts(i: Int) = pres.boxes(i).map { it.text }
        assertEquals(emptyList<String>(), texts(0))
        assertEquals(listOf("Yearly report", "8"), texts(1))
        assertEquals(listOf("Only here"), texts(2))
        assertEquals(listOf("Page 7", "Page 8", "Page 9"), pres.slides.map { s -> (s.backdrop.single() as SlideShape.TextBox).text })
    }

    /** Text in letters that are shapes: the words and the font stand behind the properties. */
    private fun letters(words: String, font: String, vararg p: Pair<Int, Int>): ByteArray {
        val (a, b) = wide(words + "\u0000") to wide(font + "\u0000")
        val all = listOf(0x80C0 to a.size, 0x80C5 to b.size) + p
        return atom(0xF00B, bytes(*all.map { (id, v) -> bytes(u16(id), i32(v)) }.toTypedArray(), a, b), all.size, 3)
    }

    @Test
    fun wordArtAndShadowsOfText() {
        fun run(color: Int, flags: Int) = atom(0x0FA1, bytes(i32(6), u16(0), i32(0), i32(6), i32(0x00040010), u16(flags), i32(color)))
        val pres = read(
            { ids -> document(ids, 1) }, master(),
            box(
                0x03EE, slideAtom(100), scheme,
                drawing(
                    background(0x01BF to 0x00100000),
                    shape(156, 2051, anchor(100, 100, 2000, 700), letters("Hello\r\nthere", "Impact", 0x00C2 to 3, 0x00C3 to (24 shl 16), 0x00FF to 0x00300020, 0x0147 to 2700, 0x0148 to 12960, 0x0181 to 0x000000FF, 0x01BF to 0x00100010, 0x01C0 to 0x00FF0000)),
                    shape(202, 2052, anchor(100, 1000, 2000, 1400), props(0x01BF to 0x00100000), text(4, "Light", run(0xFEFFFFFF.toInt(), 0x10))),
                    shape(202, 2053, anchor(100, 1600, 2000, 1900), props(0x01BF to 0x00100000), text(4, "Dark!", run(0xFE000000.toInt(), 0x10))),
                    shape(202, 2054, anchor(100, 2000, 2000, 2300), props(0x01BF to 0x00100000), text(4, "Plain", run(0xFE000000.toInt(), 0))),
                ),
            ),
        )
        for (p in listOf(pres, pres.converted())) {
            val (art, light, dark, plain) = p.boxes(0)
            assertEquals(listOf("Hello", "there"), art.paragraphs.map { it.text })
            assertEquals("textWave1", art.place.warp!!.name)
            assertEquals(12500.0, art.place.warp!!.adjust.getValue("adj1"), 0.5)
            assertEquals(10000.0, art.place.warp!!.adjust.getValue("adj2"), 0.5)
            assertTrue(art.place.warp!!.stretched)
            assertNull("the letters are painted, not the box", art.look.fill)
            val r = art.paragraphs[0].runs[0]
            assertEquals(listOf<Any?>("Impact", 24f, true, false, 0xFFFF0000, 0xFF0000FF), listOf(r.font, r.sizePt, r.bold, r.italic, r.color, r.outline?.color))
            assertEquals(Alignment.END, art.paragraphs[0].alignment)
            fun shadow(b: SlideShape.TextBox) = b.paragraphs[0].runs[0].shadow?.color
            assertEquals(listOf(0xFF000000, 0xFFC0C0C0, null), listOf(shadow(light), shadow(dark), shadow(plain)))
        }
    }

    @Test
    fun shapesInGroupsStandWhereTheGroupIs() {
        val turned = 0x0004 to (90 shl 16)
        val pres = read(
            { ids -> document(ids, 1) }, master(),
            box(
                0x03EE, slideAtom(100), scheme,
                drawing(
                    background(0x01BF to 0x00100000),
                    box(
                        0xF003, shape(0, 3000, atom(0xF009, i32(0, 0, 1000, 1000), 0, 1), anchor(576, 576, 1152, 1152), flags = 0x201),
                        shape(1, 3001, child(0, 500, 500, 1000)),
                    ),
                    // Lies on its side: the file gives the place that one sees.
                    shape(1, 3002, anchor(1152, 1152, 1440, 2304), props(turned)),
                ),
            ),
        )
        val (inside, side) = pres.slides[0].shapes.map { it.frame }
        assertEquals(listOf(914400L, 1371600L, 457200L, 457200L), listOf(inside.x, inside.y, inside.width, inside.height))
        assertEquals(90f, side.turned, 0.01f)
        assertEquals("as wide as it is high on the slide", listOf(1828800L, 457200L), listOf(side.width, side.height))
        assertEquals("around the same middle", 1828800L + 228600L, side.x + side.width / 2)
    }

    @Test
    fun listsGoOnCountingAfterConversion() {
        val words = "Four\rFive\rPlain\rArrow"
        val letters = words.length + 1
        // Which entry of the numbers belongs to a text stands in the look of its letters.
        fun run(n: Int, entry: Int, more: Int = 0, vararg rest: ByteArray) = bytes(i32(n, 0x3C00 or more), u16(entry shl 10), *rest)
        val style = atom(
            0x0FA1,
            bytes(
                i32(10), u16(0), i32(0x0501), u16(1), u16(216, 0),
                i32(6), u16(0), i32(0x0001), u16(0),
                i32(letters - 16), u16(1), i32(0x00B7 or 0x0500), u16(7, 0xF0D8, 1), i32(0xFE0000FF.toInt()), u16(360, 180),
                run(10, 0), run(letters - 10, 1, 0x20000, u16(24)),
            ),
        )
        val numbers = bytes(i32(0x03000000), u16(1, 3, 4), i32(0, 0), i32(0, 0, 0))
        val extra = box(0xF011, box(0x1388, box(0x138A, atom(0x0FBA, wide("___PPT9")), atom(0x138B, atom(0x0FAC, numbers)))))
        val pres = read(
            { ids -> document(ids, 1) }, master(),
            box(0x03EE, slideAtom(100), scheme, drawing(background(0x01BF to 0x00100000), shape(202, 2051, anchor(100, 100, 3000, 2000), extra, text(4, words, style)))),
        )
        for (p in listOf(pres, pres.converted())) {
            val all = p.boxes(0).single().paragraphs
            assertEquals(listOf("4.", "5.", null, "➢"), all.map { it.marker?.text })
            assertEquals(listOf(27f, -27f), all[0].look.let { listOf(it.indentLeft, it.firstLine) })
            assertEquals("its own colour out of the file", 0xFFFF0000, all[3].marker!!.color)
            assertEquals(24f, all[3].runs[0].sizePt!!, 0.01f)
            assertEquals(listOf(45f, -22.5f), all[3].look.let { listOf(it.indentLeft, it.firstLine) })
        }
    }

    @Test
    fun picturesStandInPlaceOfBullets() {
        val png = u8(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val signs = box(0x07D0, box(0x1388, box(0x138A, atom(0x0FBA, wide("___PPT9")), atom(0x138B, box(0x07F8, atom(0x07F9, bytes(u8(6, 6), atom(0xF01E, bytes(ByteArray(17), png), 0x6E0))))))))
        val style = atom(0x0FA1, bytes(i32(5), u16(0), i32(0x0001), u16(1), i32(5, 0)))
        val extra = box(0xF011, box(0x1388, box(0x138A, atom(0x0FBA, wide("___PPT9")), atom(0x138B, atom(0x0FAC, bytes(i32(0x00800000), u16(0), i32(0, 0)))))))
        val pres = read(
            { ids -> document(ids, 1, 1, signs) }, master(),
            box(0x03EE, slideAtom(100), scheme, drawing(background(0x01BF to 0x00100000), shape(202, 2051, anchor(100, 100, 3000, 2000), extra, text(4, "Tree", style)))),
        )
        for (p in listOf(pres, pres.converted())) {
            val first = p.boxes(0).single().paragraphs.single()
            assertEquals("•", first.marker?.text)
            assertArrayEquals(png, first.sign?.image)
        }
    }
}
