package com.office.app

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.document.RichTextTransformation
import com.office.core.docx.DocxFormatting
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.RichText
import com.office.core.text.TextDocument
import com.office.core.text.TextFormatting
import com.office.core.text.TextRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How the text of a document is laid out on the screen, and where the caret goes in it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class DocumentLookTest {

    private val measurer by lazy { TextMeasurer(createFontFamilyResolver(ApplicationProvider.getApplicationContext<Context>()), Density(3f), LayoutDirection.Ltr) }

    private fun shown(m: RichText, formatting: TextFormatting? = null, embeds: Map<Int, Embed> = emptyMap(), blocks: Map<Int, TextUnit> = emptyMap()) =
        look(m, formatting, embeds, blocks).filter(AnnotatedString(m.text))

    private fun look(m: RichText, formatting: TextFormatting?, embeds: Map<Int, Embed>, blocks: Map<Int, TextUnit>, signs: Map<Int, RichTextTransformation.Sign> = emptyMap()) =
        RichTextTransformation(m, 16.sp, Color.Gray, Color.Blue, embeds, { it.label }, formatting = formatting, blockHeights = blocks, signs = signs)

    private fun layout(t: TransformedText, width: Int = 1200) = measurer.measure(t.text, TextStyle(fontSize = 16.sp), constraints = Constraints.fixedWidth(width))

    /** Behind a line there is no empty one, and every empty line of the text has its place, the last one too. */
    @Test
    fun everyLineIsThereOnce() {
        for (text in listOf("one\ntwo\nthree", "one\n\nthree", "one\n", "", "\n\n")) {
            val t = shown(RichText.plain(text))
            assertEquals(text, text.count { it == '\n' } + 1, layout(t).lineCount)
            val l = layout(t)
            for (o in 0..text.length) assertEquals("$text at $o", text.take(o).count { it == '\n' }, l.getLineForOffset(t.offsetMapping.originalToTransformed(o)))
        }
        assertEquals("an empty document is an empty field", "", shown(RichText.empty(), DocxFormatting.ofNewDocument()).text.text)
    }

    /** Behind a line break inside a list item the text goes on below the text, without another number. */
    @Test
    fun lineBreaksKeepTheIndent() {
        val item = Paragraph(listOf(TextRun("one\ntwo")), list = ListType.NUMBERED)
        val m = RichText.fromDocument(TextDocument(listOf(item, item)))
        for (formatting in listOf(null, DocxFormatting.ofNewDocument())) {
            val t = shown(m, formatting)
            val visible = t.text.text.replace("\u200B", "|")
            assertTrue(visible, visible.contains("1.\u2002one|two|") && visible.endsWith("2.\u2002one|two"))
            val l = layout(t)
            val first = l.getHorizontalPosition(t.offsetMapping.originalToTransformed(0), true)
            val second = l.getHorizontalPosition(t.offsetMapping.originalToTransformed(4), true)
            assertEquals("indent", first, second, 16f)
            assertTrue("indent", second > 40f)
            for (o in 0..m.text.length) assertEquals(o, t.offsetMapping.transformedToOriginal(t.offsetMapping.originalToTransformed(o)))
        }
    }

    @Test
    fun hiddenTextIsNotShownAndPageBreaksStandAlone() {
        val embeds = mapOf(1 to Embed(EmbedKind.FIELD, "<w:r><w:br w:type=\"page\"/></w:r>"))
        val runs = listOf(TextRun("a"), TextRun("secret", extraXml = "<w:vanish/>"), TextRun("b"), TextRun("\uFFFC", embedId = 1), TextRun("c"))
        val m = RichText.fromDocument(TextDocument(listOf(Paragraph(runs)), embeds = embeds))
        val t = shown(m, DocxFormatting.ofNewDocument(), embeds, mapOf(1 to 28.sp))
        assertTrue(t.text.text, t.text.text.startsWith("ab\u2013") && t.text.text.endsWith("c"))
        assertEquals(3, layout(t).lineCount)
        for (o in 0..m.text.length) assertTrue(t.offsetMapping.originalToTransformed(o) in 0..t.text.length)
    }

    /** Large pictures between words have a line of their own, small ones stand between the words. */
    @Test
    fun picturesNextToTextAreShown() {
        fun picture(id: Int) = TextRun("\uFFFC", embedId = id)
        val embeds = (1..4).associateWith { Embed(EmbedKind.IMAGE, "<w:r/>", label = "x") } + (5 to Embed(EmbedKind.FIELD, "<w:r/>"))
        val blocks = (1..4).associateWith { (100 * it).sp }
        val m = RichText.fromDocument(TextDocument(listOf(
            Paragraph(listOf(picture(5), picture(1), TextRun("number")), list = ListType.NUMBERED),
            Paragraph(listOf(TextRun("ab"), picture(2), TextRun("cd"), picture(4), TextRun("ef"))),
            Paragraph(listOf(picture(1), picture(3), picture(5))),
            Paragraph.plain("end"),
        ), embeds = embeds))
        for (formatting in listOf(null, DocxFormatting.ofNewDocument())) {
            val made = look(m, formatting, embeds, blocks, mapOf(4 to RichTextTransformation.Sign(3f, 20f)))
            val t = made.filter(AnnotatedString(m.text))
            val visible = t.text.text.replace("\u200B", "")
            assertEquals("1.\u2002numberabcd${RichTextTransformation.SIGN}efend", visible)
            val l = layout(t)
            val anchors = made.blockAnchors
            assertEquals(listOf(1, 2, 4, 1, 3), anchors.map { it.embedId })
            assertEquals(listOf(false, false, true, false, false), anchors.map { it.inLine })
            for (a in anchors) {
                val line = l.getLineForOffset(a.transformedOffset)
                assertEquals('\uFFFC', m.text[a.offset])
                if (!a.inLine) assertEquals("${a.embedId} has the room it needs", 300f * a.embedId, l.getLineBottom(line) - l.getLineTop(line), 3f)
            }
            fun line(word: String) = l.getLineForOffset(t.text.text.indexOf(word))
            val room = l.getBoundingBox(anchors[2].transformedOffset)
            assertTrue("in the line of its words", line("cd") == line("ef") && room.width > 60f)
            assertEquals("above the words, number and all", l.getLineForOffset(anchors[0].transformedOffset) + 1, line("number"))
            assertEquals(l.getLineForOffset(anchors[1].transformedOffset), line("ab") + 1)
            assertEquals("no empty line behind the last one", l.getLineForOffset(anchors[4].transformedOffset) + if (formatting == null) 1 else 2, line("end"))
            for (o in 0..m.text.length) assertEquals(o, t.offsetMapping.transformedToOriginal(t.offsetMapping.originalToTransformed(o)))
        }
    }

    @Test
    fun arabicRunsFromRightToLeft() {
        val l = layout(shown(RichText.plain("\u0645\u0631\u062D\u0628\u0627\nabc")))
        assertTrue(l.getLineLeft(0) > 600f)
        assertEquals(0f, l.getLineLeft(1), 1f)
    }


    /** Line heights must follow the largest text of a paragraph, or wrapped headings overlap. */
    @Test
    fun lineHeightCoversHeadingAndLargeRuns() {
        val text = "A long document title\nBody with BIG word\nPlain body"
        var rt = RichText.plain(text).setParagraphStyle(0, 0, ParagraphStyle.TITLE)
        val big = text.indexOf("BIG")
        rt = rt.setSize(big, big + 3, 28f)
        val out = RichTextTransformation(rt, 16.sp, Color.Gray, Color.Blue).filter(AnnotatedString(rt.text)).text

        val paragraphs = out.paragraphStyles.sortedBy { it.start }
        assertEquals(3, paragraphs.size)
        for (p in paragraphs) {
            assertTrue(p.item.lineHeight.isSp)
            val largest = out.spanStyles.filter { it.start < p.end && it.end > p.start && it.item.fontSize.isSp }
                .maxOfOrNull { it.item.fontSize.value } ?: 16f
            assertTrue("line ${p.item.lineHeight.value} for text $largest", p.item.lineHeight.value >= largest * 1.2f)
        }
        assertEquals(16f * 1.85f * 1.25f, paragraphs[0].item.lineHeight.value, 0.01f)
        assertEquals(24f, paragraphs[2].item.lineHeight.value, 0.01f)
    }

    /** Every caret position must map to its own place on screen and back, or the caret sticks to run starts. */
    @Test
    fun caretOffsetsMapOneToOne() {
        val text = "First paragraph here\nitem one\nlast line"
        var rt = RichText.plain(text)
        rt = rt.toggleInline(6, 15, com.office.core.text.InlineAttr.BOLD)
        rt = rt.toggleList(21, 21, com.office.core.text.ListType.BULLET)
        val result = RichTextTransformation(rt, 16.sp, Color.Gray, Color.Blue).filter(AnnotatedString(rt.text))
        val map = result.offsetMapping
        val shown = result.text.text
        var previous = -1
        for (o in 0..text.length) {
            val t = map.originalToTransformed(o)
            assertTrue("offset $o maps to $t after $previous", t > previous)
            assertEquals(o, map.transformedToOriginal(t))
            if (o < text.length) assertEquals(if (text[o] == '\n') '\u200B' else text[o], shown[t])
            previous = t
        }
        // The bullet marker ("• ") shifts the list paragraph by two characters.
        assertEquals(21 + 2, map.originalToTransformed(21))
    }

    /** With a document's formatting: real list numbers, colours and sizes, and still a one-to-one caret mapping. */
    @Test
    fun showsDocumentFormatting() {
        val pkg = com.office.core.zip.ZipPackage.read(java.io.File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures/styled.docx").inputStream())
        val rt = RichText.fromDocument(com.office.core.docx.DocxReader.read(pkg))
        val formatting = com.office.core.docx.DocxFormatting(pkg)
        val result = RichTextTransformation(rt, 16.sp, Color.Gray, Color.Blue, formatting = formatting, background = Color.White)
            .filter(AnnotatedString(rt.text))
        val shown = result.text.text
        assertTrue(shown.contains("1.1.\u2002First child"))
        assertTrue(shown.contains("1.2.\u2002Second child"))
        assertTrue(shown.contains("a)\u2002Deep a"))
        assertTrue(shown.contains("2.\u2002Second"))

        fun spansAt(word: String) = shown.indexOf(word).let { at -> result.text.spanStyles.filter { it.start <= at && it.end > at }.map { it.item } }
        assertTrue(spansAt("red,").any { it.color == Color(0xFFC00000) })
        assertTrue(spansAt("highlighted").any { it.background == Color(0xFFFFFF00) })
        assertTrue(spansAt("Times 14").any { it.fontSize.value > 20f && it.fontFamily == androidx.compose.ui.text.font.FontFamily.Serif })
        assertTrue(spansAt("Styled Title").any { it.fontSize.value > 30f })
        assertTrue(spansAt("light word").none { it.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold })
        assertTrue(spansAt("Heading with").any { it.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold })

        val map = result.offsetMapping
        var previous = -1
        for (o in 0..rt.text.length) {
            val t = map.originalToTransformed(o)
            assertTrue("offset $o maps to $t after $previous", t > previous)
            assertEquals(o, map.transformedToOriginal(t))
            previous = t
        }
    }
}
