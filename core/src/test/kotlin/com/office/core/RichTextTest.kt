package com.office.core

import com.office.core.text.CharStyle
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.LINE_BREAK
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.RichText
import com.office.core.text.RichTextHistory
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichTextTest {
    private val bold = CharStyle(bold = true)

    @Test fun typingKeepsFormattingAroundEdit() {
        var m = RichText.plain("hello world")
        m = m.toggleInline(0, 5, InlineAttr.BOLD)
        m = m.applyEdit("hello big world", CharStyle.PLAIN)
        val doc = m.toDocument()
        assertEquals(listOf(TextRun("hello", bold = true), TextRun(" big world")), doc.paragraphs[0].runs)
    }

    @Test fun enterSplitsHeadingIntoBodyParagraph() {
        var m = RichText.plain("Title")
        m = m.setParagraphStyle(0, 0, ParagraphStyle.HEADING1)
        m = m.applyEdit("Title\nBody", CharStyle.PLAIN)
        assertEquals(listOf(ParagraphStyle.HEADING1, ParagraphStyle.NORMAL), m.paras.map { it.style })
    }

    @Test fun enterOnEmptyListItemEndsList() {
        var m = RichText.plain("item\n")
        m = m.toggleList(0, 5, ListType.BULLET)
        assertEquals(2, m.paras.count { it.list == ListType.BULLET })
        m = m.applyEdit("item\n\n", CharStyle.PLAIN)
        assertEquals("item\n", m.text)
        assertEquals(listOf(ListType.BULLET, ListType.NONE), m.paras.map { it.list })
    }

    @Test fun deletingLineBreakMergesParagraphs() {
        var m = RichText.plain("a\nb\nc")
        m = m.setParagraphStyle(2, 2, ParagraphStyle.HEADING2)
        m = m.applyEdit("ab\nc", CharStyle.PLAIN)
        assertEquals(2, m.paragraphCount)
        assertEquals(ParagraphStyle.NORMAL, m.paras[0].style)
    }

    @Test fun enterInFrontOfAHeadingMovesItDown() {
        val m = RichText.plain("Title\nBody").setParagraphStyle(0, 0, ParagraphStyle.HEADING1)
        assertEquals(listOf(ParagraphStyle.NORMAL, ParagraphStyle.HEADING1, ParagraphStyle.NORMAL), m.applyEdit("\nTitle\nBody", CharStyle.PLAIN, 1).paras.map { it.style })
        assertEquals(listOf(ParagraphStyle.HEADING1, ParagraphStyle.HEADING1, ParagraphStyle.NORMAL), m.applyEdit("Ti\ntle\nBody", CharStyle.PLAIN, 3).paras.map { it.style })
        assertEquals(listOf(ParagraphStyle.HEADING1, ParagraphStyle.NORMAL, ParagraphStyle.NORMAL), m.applyEdit("Title\n\nBody", CharStyle.PLAIN, 6).paras.map { it.style })
    }

    @Test fun removingTheEmptyLineAboveAHeadingKeepsIt() {
        val m = RichText.plain("a\n\nTitle").setParagraphStyle(3, 3, ParagraphStyle.HEADING2)
        // Backspace at the start of the heading, and at the end of the empty line.
        assertEquals(listOf(ParagraphStyle.NORMAL, ParagraphStyle.HEADING2), m.applyEdit("a\nTitle", CharStyle.PLAIN, 2).paras.map { it.style })
        assertEquals(listOf(ParagraphStyle.NORMAL, ParagraphStyle.HEADING2), m.applyEdit("a\nTitle", CharStyle.PLAIN, 1).paras.map { it.style })
    }

    @Test fun theCursorTellsWhichOfEqualLettersChanged() {
        // An empty line above a list item goes away; the item keeps its bullet.
        var m = RichText.plain("a\n\nb").toggleList(3, 3, ListType.BULLET)
        m = m.applyEdit("a\nb", CharStyle.PLAIN, 1)
        assertEquals("a\nb", m.text)
        assertEquals(listOf(ListType.NONE, ListType.BULLET), m.paras.map { it.list })
        // At its start Backspace takes the bullet first.
        val n = RichText.plain("a\nb").toggleList(2, 2, ListType.BULLET).applyEdit("ab", CharStyle.PLAIN, 1)
        assertEquals("a\nb", n.text)
        assertEquals(ListType.NONE, n.paras[1].list)
        // An "a" typed in front of a bold one is not bold.
        val bolded = RichText.plain("ab").toggleInline(0, 1, InlineAttr.BOLD)
        assertEquals(listOf(false, true, false), bolded.applyEdit("aab", CharStyle.PLAIN, 1).styles.map { it.bold })
        assertEquals(listOf(true, false, false), bolded.applyEdit("aab", CharStyle.PLAIN, 2).styles.map { it.bold })
    }

    @Test fun textFromOtherSystemsHasPlainLineEnds() {
        val m = RichText.plain("ab").applyEdit("a1\r\n2\r3b", CharStyle.PLAIN, 7)
        assertEquals("a1\n2\n3b", m.text)
        assertEquals(3, m.paragraphCount)
    }

    @Test fun lineBreaksInsideAParagraphStayThere() {
        val doc = TextDocument(listOf(Paragraph(listOf(TextRun("one\ntwo", bold = true)), list = ListType.NUMBERED), Paragraph.plain("three")))
        val m = RichText.fromDocument(doc)
        assertEquals(2, m.paragraphCount)
        assertEquals(doc.paragraphs, m.toDocument().paragraphs)
    }

    @Test fun aNewLineGoesOnInTheSameFont() {
        val big = CharStyle(sizePt = 14f)
        var m = RichText.plain("Head\ntext").setSize(5, 9, 14f).setParagraphStyle(0, 0, ParagraphStyle.HEADING1)
        m = m.applyEdit("Head\ntext\n", m.typingStyleAt(9), 10)
        assertEquals(big, m.typingStyleAt(10))
        // Not from a heading into the text below it.
        val n = RichText.plain("Head\n").setSize(0, 4, 20f).setParagraphStyle(0, 0, ParagraphStyle.HEADING1)
        assertEquals(CharStyle.PLAIN, n.typingStyleAt(5))
    }

    @Test fun theEndOfASectionStaysWithTheLastPart() {
        val end = "<w:sectPr><w:pgSz w:w=\"1\"/></w:sectPr>"
        val m = RichText.fromDocument(TextDocument(listOf(Paragraph(listOf(TextRun("ab")), extraXml = "<w:pageBreakBefore/>$end"), Paragraph.plain("c"))))
        val split = m.applyEdit("a\nb\nc", CharStyle.PLAIN, 2)
        assertEquals(listOf("<w:pageBreakBefore/>", end, null), split.paras.map { it.extraXml })
        assertEquals(listOf("<w:pageBreakBefore/>$end", null), split.applyEdit("ab\nc", CharStyle.PLAIN, 1).paras.map { it.extraXml })
        // Without the formatting it is still the end of a section.
        assertEquals(end, split.paras[1].cleared().extraXml)
        val typed = m.applyEdit("ab\n\nc", CharStyle.PLAIN, 3)
        assertEquals(listOf("<w:pageBreakBefore/>", end, null), typed.paras.map { it.extraXml })
    }

    @Test fun aListBelowAListGoesOnWithIt() {
        val item = Paragraph(listOf(TextRun("one")), list = ListType.NUMBERED, numXml = "<w:numPr/>", numType = ListType.NUMBERED)
        val m = RichText.fromDocument(TextDocument(listOf(item, Paragraph.plain("two")))).toggleList(4, 4, ListType.NUMBERED)
        assertEquals("<w:numPr/>", m.paras[1].numXml)
        assertEquals(ListType.NUMBERED, m.paras[1].numType)
    }

    @Test fun theHistoryGivesBackEveryStep() {
        val random = java.util.Random(7)
        val history = RichTextHistory<Int>(limit = 50)
        val steps = ArrayList<RichText>()
        var m = RichText.plain("one\ntwo\nthree")
        repeat(60) { n ->
            history.push(m, n)
            steps += m
            val at = random.nextInt(m.text.length + 1)
            val end = minOf(m.text.length, at + random.nextInt(4))
            m = when (n % 5) {
                0 -> m.replace(at, end, "x\ny", CharStyle(bold = true))
                1 -> m.replace(at, end, "", CharStyle.PLAIN)
                2 -> m.toggleInline(at, end, InlineAttr.ITALIC)
                3 -> m.toggleList(at, end, ListType.BULLET)
                else -> m.replace(at, at, "aaa", CharStyle.PLAIN)
            }
        }
        for (n in 59 downTo 10) assertEquals(steps[n] to n, history.pop())
        assertNull(history.pop())
        assertTrue(history.isEmpty)
    }

    @Test fun signsForPicturesAreNotPasted() {
        val m = RichText.plain("ab").applyEdit("a1\uFFFC\u000B2\u2029b", CharStyle.PLAIN, 6)
        assertEquals("a1${LINE_BREAK}2\nb", m.text)
    }

    @Test fun wordsAreCountedWhereTheyAre() {
        val table = Embed(EmbedKind.TABLE, "", block = true, label = "1×2", tableRows = listOf(listOf("cell one", "two")))
        val link = Embed(EmbedKind.LINK, "", label = "the site")
        val doc = TextDocument(
            listOf(
                Paragraph(listOf(TextRun("See "), TextRun("\uFFFC", embedId = 2), TextRun(", please."))),
                Paragraph(listOf(TextRun("\uFFFC", embedId = 1))),
                Paragraph.plain("  "),
                Paragraph.plain("日本語 text"),
            ),
            embeds = mapOf(1 to table, 2 to link),
        )
        assertEquals(4 + 3 + 4, doc.wordCount)
        assertEquals("See the site, please.".length + "cell onetwo".length + 2 + "日本語 text".length, doc.characterCount)
        assertEquals(4, doc.paragraphCount)
    }

    @Test fun aChosenStyleIsNotSwitchedOff() {
        val m = RichText.plain("a\nb").setParagraphStyle(0, 0, ParagraphStyle.HEADING1)
        assertEquals(listOf(ParagraphStyle.HEADING1, ParagraphStyle.HEADING1), m.setParagraphStyle(0, 3, ParagraphStyle.HEADING1, toggle = false).paras.map { it.style })
        assertEquals(listOf(ParagraphStyle.HEADING1, ParagraphStyle.NORMAL), m.setParagraphStyle(0, 0, ParagraphStyle.HEADING1, toggle = false).paras.map { it.style })
        assertEquals(listOf(ParagraphStyle.NORMAL, ParagraphStyle.NORMAL), m.setParagraphStyle(0, 3, ParagraphStyle.NORMAL, toggle = false).paras.map { it.style })
    }

    @Test fun toggleIsSymmetric() {
        var m = RichText.plain("abc")
        m = m.toggleInline(0, 3, InlineAttr.ITALIC).toggleInline(0, 3, InlineAttr.ITALIC)
        assertTrue(m.styles.all { it == CharStyle.PLAIN })
    }

    @Test fun replaceAllAndDocumentRoundTrip() {
        val doc = TextDocument(listOf(Paragraph(listOf(TextRun("Merhaba "), TextRun("dünya", bold = true))), Paragraph.plain("dünya!")))
        val m = RichText.fromDocument(doc)
        assertEquals(doc.paragraphs, m.toDocument().paragraphs)
        val (r, n) = m.replaceAll("dünya", "evren")
        assertEquals(2, n)
        assertEquals("Merhaba evren\nevren!", r.text)
        assertEquals(bold, r.styleAt(8))
    }
}
