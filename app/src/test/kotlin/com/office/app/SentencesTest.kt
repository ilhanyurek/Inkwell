package com.office.app

import com.office.app.ui.pdf.PdfWord
import com.office.app.ui.pdf.Sentences
import org.junit.Assert.assertEquals
import org.junit.Test

/** Read aloud says a page sentence by sentence, with words broken at a line end joined again. */
class SentencesTest {

    private fun words(vararg lines: String): List<PdfWord> = lines.flatMapIndexed { line, text ->
        text.split(' ').mapIndexed { i, w -> PdfWord(w, i * 0.1f, line * 0.05f, i * 0.1f + 0.08f, line * 0.05f + 0.03f, line) }
    }

    @Test
    fun splitsAtFullStopsAndJoinsBrokenWords() {
        val s = Sentences.of(3, words("The fee is due. Pay by the", "end of the month! Late pay-", "ments carry interest", "Thanks"))
        assertEquals(
            listOf("The fee is due.", "Pay by the end of the month!", "Late payments carry interest Thanks"),
            s.map { it.text },
        )
        assertEquals(listOf(3, 3, 3), s.map { it.page })
        assertEquals(listOf("Pay", "by", "the", "end", "of", "the", "month!"), s[1].words.map { it.text })
    }

    @Test
    fun keepsHyphensThatBelongToTheWord() {
        assertEquals("A well-known fact", Sentences.say(words("A well-known fact")))
        assertEquals("payments", Sentences.say(words("pay-", "ments")))
        assertEquals("pages 3 - 5", Sentences.say(words("pages 3 -", "5")))
    }

    @Test
    fun cutsLongTextWithoutFullStopsAtALineEnd() {
        val line = (1..20).joinToString(" ") { "word$it" }
        val s = Sentences.of(0, words(line, line, line, line))
        assertEquals(listOf(60, 20), s.map { it.words.size })
    }

    @Test
    fun emptyPageHasNoSentences() {
        assertEquals(emptyList<Any>(), Sentences.of(0, emptyList()))
    }
}
