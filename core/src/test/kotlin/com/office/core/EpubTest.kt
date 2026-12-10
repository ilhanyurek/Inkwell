package com.office.core

import com.office.core.epub.BookBlock
import com.office.core.epub.Epub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubTest {

    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes() }

    private fun check(name: String) {
        val book = Epub.read(fixture(name))
        assertEquals("The Inkwell Sampler", book.title)
        assertEquals("Sample Author", book.author)
        val titles = book.toc.map { it.title }
        assertTrue(titles.toString(), titles.containsAll(listOf("Getting started", "A section", "The second chapter")))
        val first = book.chapters[book.toc.first { it.title == "Getting started" }.chapter]
        val blocks = first.blocks
        assertEquals(BookBlock.Heading(1, listOf(com.office.core.epub.BookRun("Getting started", bold = true))), blocks.first())
        val para = blocks.filterIsInstance<BookBlock.Text>().first { it.plainText.startsWith("This is the") }
        assertEquals("This is the first chapter with bold text and code.", para.plainText)
        assertTrue(para.runs.single { it.text == "first" }.italic)
        assertTrue(para.runs.single { it.text == "code" }.code)
        val items = blocks.filterIsInstance<BookBlock.Text>().filter { it.marker != null }.map { it.marker + " " + it.plainText }
        assertEquals(listOf("• Apples", "• Pears", "1. One", "2. Two"), items)
        assertTrue(blocks.filterIsInstance<BookBlock.Text>().single { it.plainText == "A quoted line." }.quote)
        val image = blocks.filterIsInstance<BookBlock.Image>().single()
        assertNotNull(book.resource(image.path))
        assertTrue(blocks.any { it.plainText.contains("İzmir, Şirin") && it.plainText.contains("—") })
        val section = book.toc.single { it.title == "A section" }
        assertEquals("A section", book.chapters[section.chapter].blocks[section.block].plainText)
        assertTrue(book.wordCount > 30)
    }

    @Test fun epub3() = check("book.epub")

    @Test fun epub2() = check("book-epub2.epub")
}
