package com.office.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.pdf.PdfText
import com.office.app.ui.pdf.PdfTextBlock
import com.office.app.ui.pdf.PdfTextStyle
import com.office.app.ui.pdf.PdfWords
import com.office.app.ui.pdf.TextFrame
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDFontFactory
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The text of a PDF is changed in place: whichever way it runs, whatever program wrote it, in any script. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfTextTest {

    private val dir = File(System.getProperty("user.dir"), "build/pdf").apply { mkdirs() }

    private fun page(rotation: Int = 0, draw: (PDDocument, PDPageContentStream) -> Unit): PDDocument = PDDocument().apply {
        val page = PDPage(PDRectangle(420f, 300f)).also { it.rotation = rotation }
        addPage(page)
        PDPageContentStream(this, page).use { draw(this, it) }
    }

    /** Saved under [name], to look at, and read again. */
    private fun PDDocument.reloaded(name: String): PDDocument {
        val file = File(dir, "text_$name.pdf")
        save(file)
        close()
        return PDDocument.load(file)
    }

    private fun PDPageContentStream.line(text: String, x: Float, y: Float, font: PDFont = PDType1Font.HELVETICA, size: Float = 12f, angle: Int = 0) {
        beginText()
        setFont(font, size)
        setTextMatrix(TextFrame(angle).matrix(x, y))
        showText(text)
        endText()
    }

    private fun PDDocument.text(page: Int = 0) = PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(this).trim()

    private fun PDDocument.block(text: String): PdfTextBlock = PdfText.blocks(this, 0).let { all ->
        all.firstOrNull { it.text == text } ?: throw AssertionError("No paragraph \"$text\", but ${all.map { it.text }}")
    }

    /** Changes the paragraph [old] to [new] as if it was typed. */
    private fun PDDocument.change(old: String, new: String, style: (PdfTextStyle) -> PdfTextStyle = { it }) =
        block(old).let { PdfText.replace(this, it, new, style(it.style), 0xFFFFFF) }

    private fun PdfTextBlock.looks(): List<Pair<String, PdfTextStyle>> {
        var at = 0
        return runs.map { r -> text.substring(at, at + r.length).also { at += r.length } to r.style }
    }

    /** Where a point of the shown page is in its content, for a page of 420 x 300 turned by [rotation]. */
    private fun place(rotation: Int, x: Float, y: Float): Pair<Float, Float> {
        val (w, h) = 420f to 300f
        // The frame in which the text is upright starts at the corner that is shown at the bottom left.
        val (fx, fy) = when (rotation) { 90 -> 0f to -w; 180 -> -w to -h; 270 -> -h to 0f; else -> 0f to 0f }
        return x + fx to y + fy
    }

    @Test
    fun textOnTurnedPagesIsReadAndWrittenUpright() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val shownWidth = if (rotation % 180 == 0) 420f else 300f
            val shownHeight = if (rotation % 180 == 0) 300f else 420f
            val doc = page(rotation) { _, cs ->
                fun put(text: String, x: Float, y: Float, font: PDFont = PDType1Font.HELVETICA) = place(rotation, x, y).let { (px, py) -> cs.line(text, px, py, font, angle = rotation) }
                put("A heading above", 40f, 214f, PDType1Font.HELVETICA_BOLD)
                put("The first line of a paragraph", 40f, 200f)
                put("and the second one.", 40f, 186f)
                put("Another paragraph", 40f, 150f)
            }.reloaded("turned_$rotation")
            val what = "page turned by $rotation"
            assertEquals(what, listOf("A heading above", "The first line of a paragraph and the second one.", "Another paragraph"), PdfText.blocks(doc, 0).map { it.text })
            val block = doc.block("The first line of a paragraph and the second one.")
            assertEquals(what, 0, block.turn)
            assertEquals(what, 2, block.lineCount)
            assertEquals(what, 14f, block.lineSpacing, 0.1f)
            assertEquals("$what: left", 40f / shownWidth, block.left, 0.002f)
            assertEquals("$what: top", (shownHeight - 200f - 12f * 0.95f) / shownHeight, block.top, 0.002f)

            doc.change(block.text, "The first line of a changed paragraph and one more.")
            val after = doc.reloaded("turned_${rotation}_after")
            assertEquals(what, listOf("A heading above", "The first line of a changed paragraph and one more.", "Another paragraph"), PdfText.blocks(after, 0).map { it.text })
            val again = after.block("The first line of a changed paragraph and one more.")
            assertEquals("$what: still at the left", block.left, again.left, 0.002f)
            assertEquals("$what: still at the top", block.top, again.top, 0.002f)
            assertTrue("$what: broken into lines as wide as before", again.lineCount >= 2 && again.right <= block.right + 0.01f)
            // Words are found where they are seen.
            val words = PdfWords.of(after, 0)
            val changed = words.first { it.text == "changed" }
            assertTrue("$what: ${changed.top}", changed.top > block.top - 0.01f && changed.bottom < block.bottom + 0.01f && changed.right - changed.left > changed.bottom - changed.top)
            after.close()
        }
    }

    @Test
    fun textThatRunsAnotherWayKeepsItsDirection() {
        val doc = page { _, cs ->
            cs.line("Written upwards", 60f, -40f, angle = 90)
            cs.line("in two lines here", 60f, -54f, angle = 90)
            cs.line("Written downwards", -260f, 380f, angle = 270)
            cs.line("Upside down", -300f, -60f, angle = 180)
            cs.line("As usual", 100f, 200f)
        }.reloaded("directions")
        val before = PdfText.blocks(doc, 0).associateBy { it.text }
        assertEquals(setOf("As usual", "Written upwards in two lines here", "Written downwards", "Upside down"), before.keys)
        assertEquals("text that runs up is turned back by a quarter", 270, before.getValue("Written upwards in two lines here").turn)
        assertEquals(90, before.getValue("Written downwards").turn)
        assertEquals(180, before.getValue("Upside down").turn)
        doc.change("Written upwards in two lines here", "Still going upwards in two lines")
        doc.change("Written downwards", "Down it goes")
        doc.change("Upside down", "On its head")
        val after = doc.reloaded("directions_after")
        val blocks = PdfText.blocks(after, 0).associateBy { it.text }
        for ((old, new) in listOf("Written upwards in two lines here" to "Still going upwards in two lines", "Written downwards" to "Down it goes", "Upside down" to "On its head", "As usual" to "As usual")) {
            val (a, b) = before.getValue(old) to (blocks[new] ?: throw AssertionError("\"$new\" is missing: ${blocks.keys}"))
            assertEquals(new, a.angle, b.angle)
            assertEquals("$new starts in the same place", a.corner.x, b.corner.x, 0.003f)
            assertEquals("$new starts in the same place", a.corner.y, b.corner.y, 0.003f)
        }
        after.close()
    }

    /** Browsers draw pages enlarged and upside down, and turn the letters back. */
    @Test
    fun theSizeIsTheOneThatIsSeen() {
        val doc = page { _, cs ->
            cs.transform(Matrix(0.24f, 0f, 0f, -0.24f, 0f, 300f))
            cs.beginText()
            cs.setFont(PDType1Font.HELVETICA, 45.8333f)
            cs.setTextMatrix(Matrix(1f, 0f, 0f, -1f, 200f, 400f))
            cs.showText("Printed by a browser")
            cs.endText()
        }.reloaded("browser")
        val block = doc.block("Printed by a browser")
        assertEquals(11f, block.style.sizePt, 0.05f)
        assertEquals(48f, block.x0, 0.1f)
        doc.change("Printed by a browser", "Printed by this browser")
        val after = doc.reloaded("browser_after")
        val again = after.block("Printed by this browser")
        assertEquals(11f, again.style.sizePt, 0.05f)
        assertEquals(48f, again.x0, 0.1f)
        assertEquals(block.firstBaseline, again.firstBaseline, 0.1f)
        after.close()
    }

    @Test
    fun wordsKeepTheirLookWhenOthersAreChanged() {
        val doc = page { _, cs ->
            cs.beginText()
            cs.newLineAtOffset(40f, 200f)
            fun put(text: String, font: PDFont, rgb: Int = 0) {
                cs.setFont(font, 12f)
                cs.setNonStrokingColor((rgb shr 16 and 255) / 255f, (rgb shr 8 and 255) / 255f, (rgb and 255) / 255f)
                cs.showText(text)
            }
            put("The total is ", PDType1Font.HELVETICA)
            put("40 euros", PDType1Font.HELVETICA_BOLD)
            put(" until ", PDType1Font.HELVETICA)
            put("Friday", PDType1Font.HELVETICA_OBLIQUE, 0xCC0000)
            put(" at noon.", PDType1Font.HELVETICA)
            cs.endText()
        }.reloaded("looks")
        val old = "The total is 40 euros until Friday at noon."
        val block = doc.block(old)
        assertEquals(listOf("The total is ", "40 euros", " until ", "Friday", " at noon."), block.looks().map { it.first })
        doc.change(old, "The total is 40 euros before Friday at noon.")
        val after = doc.reloaded("looks_after")
        val looks = after.block("The total is 40 euros before Friday at noon.").looks().associate { it.first.trim() to it.second }
        assertTrue("$looks", looks.getValue("40 euros").bold && !looks.getValue("before").bold)
        assertEquals(0xCC0000, looks.getValue("Friday").rgb)
        assertTrue(looks.getValue("Friday").italic)
        assertEquals(0, looks.getValue("at noon.").rgb)

        // A look given to the whole paragraph changes only what it says.
        after.change("The total is 40 euros before Friday at noon.", "The total is 40 euros before Friday at noon.") { it.copy(sizePt = 14f, rgb = 0x2F56B8) }
        val larger = after.reloaded("looks_larger").use { it.block("The total is 40 euros before Friday at noon.").looks().associate { l -> l.first.trim() to l.second } }
        assertTrue("$larger", larger.values.all { it.sizePt == 14f && it.rgb == 0x2F56B8 })
        assertTrue(larger.getValue("40 euros").bold && larger.getValue("Friday").italic && !larger.getValue("before").bold)
    }

    @Test
    fun boldWordsDoNotTearAParagraphApart() {
        val doc = page { _, cs ->
            fun put(y: Float, vararg parts: Pair<String, PDFont>) {
                cs.beginText(); cs.newLineAtOffset(40f, y)
                for ((t, f) in parts) { cs.setFont(f, 12f); cs.showText(t) }
                cs.endText()
            }
            val (n, b) = PDType1Font.HELVETICA to PDType1Font.HELVETICA_BOLD
            put(240f, "A bold heading" to b)
            put(226f, "The price of " to n, "one new kitchen with" to b)
            put(212f, "everything that belongs to it" to b)
            put(198f, "and its delivery" to b, " is not known yet." to n)
            put(184f, "Another heading" to b)
        }.reloaded("bold")
        assertEquals(
            listOf("A bold heading", "The price of one new kitchen with everything that belongs to it and its delivery is not known yet.", "Another heading"),
            PdfText.blocks(doc, 0).map { it.text },
        )
        doc.close()
    }

    /** Fonts in a file often hold just the letters used, and do not say which. */
    @Test
    fun theFontOfTheFileGoesOnBeingUsed() {
        val doc = page { doc, cs ->
            cs.line("Ağaçların gölgesi serin olur", 40f, 200f, File(System.getProperty("user.dir"), "src/main/res/font/figtree_regular.ttf").inputStream().use { PDType0Font.load(doc, it) })
        }.reloaded("subset")
        val block = doc.block("Ağaçların gölgesi serin olur")
        assertTrue(block.fontName, block.fontName.endsWith("Figtree-Regular"))
        doc.change(block.text, "Serin olur ağaçların gölgesi".lowercase())
        val after = doc.reloaded("subset_after")
        val again = after.block("serin olur ağaçların gölgesi")
        assertEquals("the same font", block.fontName, again.fontName)
        assertEquals(1, again.runs.size)
        // Letters it does not have come from another font.
        after.change(again.text, "serin olur XYZ gölgesi")
        after.reloaded("subset_other").use { last ->
            val mixed = last.block("serin olur XYZ gölgesi")
            assertEquals(block.fontName, mixed.fontName)
            assertEquals("no more than one font was added", 2, last.getPage(0).resources.fontNames.count())
        }
    }

    @Test
    fun listsAddressesAndTablesStayApart() {
        val doc = page { _, cs ->
            cs.line("1.", 40f, 280f); cs.line("The first point goes on", 58f, 280f)
            cs.line("into a second line", 58f, 266f)
            cs.line("2.", 40f, 252f); cs.line("The second point", 58f, 252f)
            cs.line("- one", 40f, 228f); cs.line("- two", 40f, 214f)
            cs.line("The Company Ltd", 40f, 190f)
            cs.line("12 Long Street, second floor", 40f, 176f)
            cs.line("London", 40f, 162f)
            for ((i, row) in listOf("Apples" to "12.50", "Pears" to "3.20", "Plums" to "144.00").withIndex()) {
                cs.line(row.first, 40f, 130f - 16 * i)
                cs.line(row.second, 200f, 130f - 16 * i)
            }
            cs.line("See the note", 40f, 70f); cs.line("2", 40f + PDType1Font.HELVETICA.getStringWidth("See the note") * 0.012f, 74.5f, size = 7f)
            cs.line("below for more.", 122f, 70f)
        }.reloaded("list")
        assertEquals(
            listOf(
                "1.", "The first point goes on into a second line", "2.", "The second point", "- one", "- two",
                "The Company Ltd\n12 Long Street, second floor London",
                "Apples", "12.50", "Pears", "3.20", "Plums", "144.00", "See the note2 below for more.",
            ),
            PdfText.blocks(doc, 0).map { it.text },
        )
        doc.change("The Company Ltd\n12 Long Street, second floor London", "The Company Ltd\n12 Long Street, third floor London")
        doc.change("See the note2 below for more.", "See the footnote2 below for more.")
        doc.change("3.20", "3.45")
        val after = doc.reloaded("list_after")
        val address = after.block("The Company Ltd\n12 Long Street, third floor London")
        assertEquals(3, address.lineCount)
        assertEquals("the sign of the footnote is still small", listOf(12f, 7f, 12f), after.block("See the footnote2 below for more.").runs.map { it.style.sizePt })
        assertEquals("3.45", PdfText.blocks(after, 0)[10].text)
        after.close()
    }

    /** Lines may be nearer to each other than their letters are tall. */
    @Test
    fun nothingButTheParagraphIsTaken() {
        val doc = page { _, cs ->
            cs.line("TIGHT HEADING", 40f, 208f, PDType1Font.HELVETICA_BOLD, 14f)
            cs.line("Text close below", 40f, 199f, size = 12f)
            cs.line("And more, close to it", 40f, 190f, PDType1Font.HELVETICA_BOLD, 9f)
            // Drawn twice to look bold.
            cs.line("Twice", 40f, 120f); cs.line("Twice", 40.3f, 120f)
        }.reloaded("tight")
        doc.change("Text close below", "Changed")
        assertEquals("letters drawn twice are read once", "Twice", doc.block("Twice").text)
        doc.change("Twice", "Once")
        val after = doc.reloaded("tight_after")
        val text = after.text()
        assertEquals(listOf("TIGHT HEADING", "Changed", "And more, close to it", "Once"), text.lines().map { it.trim() }.sortedBy { listOf("TIGHT HEADING", "Changed", "And more, close to it", "Once").indexOf(it) })
        after.close()
    }

    @Test
    fun evenLinesStayEven() {
        val words = "Justified text is spread out so that every line but the last one ends in the same place on the right, which looks tidy.".split(' ')
        val font = PDType1Font.TIMES_ROMAN
        fun wide(s: String) = font.getStringWidth(s) * 0.012f
        val doc = page { _, cs ->
            var y = 240f
            var row = ArrayList<String>()
            fun flush(last: Boolean) {
                val gap = if (last) wide(" ") else (200f - row.sumOf { wide(it).toDouble() }.toFloat()) / (row.size - 1)
                var x = 40f
                for (w in row) { cs.line(w, x, y, font); x += wide(w) + gap }
                y -= 15f
                row = ArrayList()
            }
            for (w in words) { if (wide((row + w).joinToString(" ")) > 200f) flush(false); row += w }
            flush(true)
        }.reloaded("even")
        val text = words.joinToString(" ")
        assertEquals("both sides", 3, doc.block(text).style.align)
        val new = text.replace("tidy", "good in a letter")
        doc.change(text, new)
        val after = doc.reloaded("even_after")
        val block = after.block(new)
        assertEquals(3, block.style.align)
        assertTrue(block.fontName, block.fontName.startsWith("Times"))
        val ends = PdfWords.of(after, 0).groupBy { it.line }.values.map { l -> l.maxOf { it.right } * 420f }
        assertTrue("$ends", ends.dropLast(1).all { kotlin.math.abs(it - 240f) < 0.6f })
        after.close()
    }

    /** Helvetica whose letters stand for those of another script. */
    private fun standIn(doc: PDDocument, letters: Map<Char, String>): PDFont {
        val map = "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CMapName /X def\n1 begincodespacerange\n<00> <FF>\nendcodespacerange\n" +
            "${letters.size} beginbfchar\n" + letters.entries.joinToString("") { (c, u) -> "<%02X> <%s>\n".format(c.code, u.map { "%04X".format(it.code) }.joinToString("")) } +
            "endbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n"
        return PDFontFactory.createFont(COSDictionary().apply {
            setItem(COSName.TYPE, COSName.FONT)
            setItem(COSName.SUBTYPE, COSName.TYPE1)
            setItem(COSName.BASE_FONT, COSName.getPDFName("Helvetica"))
            setItem(COSName.ENCODING, COSName.WIN_ANSI_ENCODING)
            setItem(COSName.TO_UNICODE, doc.document.createCOSStream().apply { createOutputStream().use { it.write(map.toByteArray()) } })
        })
    }

    @Test
    fun rightToLeftTextIsReadAndWrittenAsItIsSpelled() {
        // Letters lie from left to right in the file: the last one of the line first; one glyph stands for two letters.
        val doc = page { doc, cs ->
            val font = standIn(doc, mapOf('a' to "\u0645", 'b' to "\u0644\u0627", 'c' to "\u0633", ' ' to " ", '4' to "4", '2' to "2", 'd' to "\u0628", 'e' to "\u0643"))
            cs.line("42 ed abc", 300f, 200f, font)
        }.reloaded("arabic")
        val old = "\u0633\u0644\u0627\u0645 \u0628\u0643 42"
        val block = doc.block(old)
        assertEquals("to the right", 2, block.style.align)
        assertEquals(listOf("\u0633\u0644\u0627\u0645", "\u0628\u0643", "42"), PdfWords.of(doc, 0).map { it.text })
        val new = "\u0647\u0630\u0627 \u0646\u0635 \u062C\u062F\u064A\u062F \u0641\u064A 2026 \u0648\u0647\u0648 \u0623\u0637\u0648\u0644 \u0645\u0646 \u0627\u0644\u0633\u0627\u0628\u0642 \u0628\u0643\u062B\u064A\u0631 \u062C\u062F\u0627"
        doc.change(old, new)
        val after = doc.reloaded("arabic_after")
        val again = after.block(new)
        assertEquals("still ends at the right", block.x1, again.x1, 0.5f)
        assertEquals(new.split(' '), PdfWords.of(after, 0).map { it.text })
        // And changed once more, as text like any other.
        after.change(new, "\u0634\u0643\u0631\u0627")
        after.reloaded("arabic_last").use { assertEquals(listOf("\u0634\u0643\u0631\u0627"), PdfText.blocks(it, 0).map { b -> b.text }) }
    }

    @Test
    fun scriptsWithoutSpacesAreBrokenAnywhere() {
        val signs = "\u3053\u308C\u306F\u6587\u66F8\u306E\u6BB5\u843D\u3067\u3059\u3002"
        val doc = page { doc, cs ->
            val font = standIn(doc, signs.mapIndexed { i, c -> 'a' + i to c.toString() }.toMap())
            cs.line("abcdef", 40f, 200f, font); cs.line("ghijk", 40f, 185f, font)
        }.reloaded("japanese")
        assertEquals(signs, PdfText.blocks(doc, 0).single().text)
        val new = signs.dropLast(1) + "\u306D\u3001\u305D\u3046\u601D\u3044\u307E\u3059\u3002"
        doc.change(signs, new)
        val after = doc.reloaded("japanese_after")
        assertEquals(new, PdfText.blocks(after, 0).joinToString("") { it.text })
        after.close()
    }

    @Test
    fun wordsAreReadInTheOrderPeopleRead() {
        val columns = page { _, cs ->
            cs.line("Written last, read first", 40f, 260f)
            for (i in 0 until 4) cs.line("left${i + 1} of-a-column-that-goes-on-to-the-middle", 40f, 230f - 14 * i, size = 8f)
            for (i in 0 until 4) cs.line("right${i + 1} of-a-column-that-goes-on-to-the-edge", 220f, 230f - 14 * i, size = 8f)
        }.reloaded("columns")
        fun PDDocument.words() = PdfWords.of(this, 0).map { it.text }
        assertEquals("one column after the other", listOf("Written", "last,", "read", "first") + (1..4).map { "left$it" } + (1..4).map { "right$it" }, columns.words().filterNot { "column" in it })
        columns.close()

        // What was filled in last is at the end of the file, but belongs further up.
        val form = page { _, cs ->
            cs.line("Name:", 40f, 260f); cs.line("Town:", 40f, 240f); cs.line("Signed:", 40f, 220f)
            cs.line("Ada", 120f, 260f); cs.line("London", 120f, 240f)
            cs.line("Heading", 40f, 280f)
        }.reloaded("filled")
        assertEquals(listOf("Heading", "Name:", "Ada", "Town:", "London", "Signed:"), form.words())
        form.close()

        // A table whose columns are in the file one after the other is read row by row.
        val table = page { _, cs ->
            for ((x, column) in listOf(40f to listOf("Apples", "Pears", "Plums"), 150f to listOf("red", "green", "blue"))) column.forEachIndexed { i, t -> cs.line(t, x, 200f - 16 * i) }
        }.reloaded("table")
        assertEquals(listOf("Apples", "red", "Pears", "green", "Plums", "blue"), table.words())
        table.close()
    }

    /** What is drawn on several pages is changed on one only, and is really gone there. */
    @Test
    fun textInPartsUsedOnOtherPagesIsChangedOnOne() {
        val doc = PDDocument()
        val inner = PDFormXObject(doc).apply {
            resources = PDResources().apply { put(COSName.getPDFName("F1"), PDType1Font.HELVETICA) }
            bBox = PDRectangle(420f, 300f)
            contentStream.createOutputStream().use { it.write("BT /F1 12 Tf 40 200 Td (Shared heading) Tj 0 -40 Td [(Shared) -250 (footer)] TJ ET".toByteArray()) }
        }
        val outer = PDFormXObject(doc).apply {
            resources = PDResources().apply { put(COSName.getPDFName("In"), inner) }
            bBox = PDRectangle(420f, 300f)
            contentStream.createOutputStream().use { it.write("q 1 0 0 1 10 0 cm /In Do Q".toByteArray()) }
        }
        repeat(2) { i ->
            val page = PDPage(PDRectangle(420f, 300f))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs -> cs.drawForm(outer); cs.line("Page ${i + 1}", 40f, 40f) }
        }
        val saved = doc.reloaded("shared")
        saved.change("Shared heading", "Its own heading")
        val after = saved.reloaded("shared_after")
        assertFalse(after.text(0), after.text(0).contains("Shared heading"))
        assertTrue(after.text(0), after.text(0).contains("Its own heading") && after.text(0).contains("Shared footer") && after.text(0).contains("Page 1"))
        assertTrue(after.text(1), after.text(1).contains("Shared heading") && !after.text(1).contains("Its own heading"))
        after.close()
    }

    @Test
    fun aTapPutsTheCursorWhereItLands() {
        val doc = page { _, cs -> cs.line("First line of text", 40f, 200f); cs.line("and the second", 40f, 186f) }.reloaded("tap")
        val block = doc.block("First line of text and the second")
        val at = block.text.indexOf("second")
        val x = PDType1Font.HELVETICA.getStringWidth("and the ") * 0.012f
        assertEquals(at, block.cursorAt(x + 0.5f, 12f * 0.95f + 14f - 3f))
        assertEquals("behind the last letter", block.text.length, block.cursorAt(300f, 24f))
        assertEquals(0, block.cursorAt(-5f, 4f))
        assertNotEquals(at, block.cursorAt(x + 0.5f, 4f))
        assertEquals("in the middle of a word: at its nearer end", "First line".length, block.cursorAt(PDType1Font.HELVETICA.getStringWidth("First lin") * 0.012f, 4f))
        doc.close()
    }

    @Test
    fun newLettersLookLikeTheOnesTheyReplace() {
        val text = "one two three"
        val ids = IntArray(text.length) { it }
        assertEquals("typed after a word", listOf(6, 6, 6), PdfTextBlock.follow(text, "one twoabc three", ids).slice(7..9).map { it })
        assertEquals("typed over a word", List(5) { 4 }, PdfTextBlock.follow(text, "one seven three", ids).slice(4..8).map { it })
        assertEquals("typed at the start", listOf(0, 0, 1), PdfTextBlock.follow(text, "xone two three", ids).take(3))
    }
}
