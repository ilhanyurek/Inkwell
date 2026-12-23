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

    /** A small book of [files] in reading order; [more] are its other parts. */
    private fun book(files: List<Pair<String, String>>, more: List<Pair<String, String>> = emptyList(), spine: (String) -> String = { "" }, metadata: String = ""): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val items = (files + more).withIndex().joinToString("") { (i, f) ->
            val type = when (f.first.substringAfterLast('.')) { "css" -> "text/css"; "png" -> "image/png"; "ncx" -> "application/x-dtbncx+xml"; else -> "application/xhtml+xml" }
            """<item id="i$i" href="${f.first}" media-type="$type"${if (f.first == "nav.xhtml") " properties=\"nav\"" else ""}/>"""
        }
        val refs = files.indices.joinToString("") { """<itemref idref="i$it" ${spine(files[it].first)}/>""" }
        val parts = listOf(
            "mimetype" to Epub.MIME,
            "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""",
            "OEBPS/book.opf" to """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>T</dc:title>$metadata</metadata><manifest>$items</manifest><spine>$refs</spine></package>""",
        ) + (files + more).map { "OEBPS/" + it.first to if (it.first.endsWith("html") && !it.second.startsWith("<html")) "<html><head><title>x</title></head><body>${it.second}</body></html>" else it.second }
        com.office.core.zip.ZipPackage.write(out, parts.map { it.first to it.second.toByteArray() })
        return out.toByteArray()
    }

    private fun texts(bytes: ByteArray) = Epub.read(bytes).chapters.flatMap { it.blocks }.filterIsInstance<BookBlock.Text>()

    @Test fun listItemsKeepTheirMarkers() {
        val t = texts(book(listOf("a.xhtml" to """<ul><li><p>One</p><p>more of one</p></li><li><div>Two</div><ol type="a"><li><p>inner</p></li></ol></li></ul><ol start="4"><li>Four</li><li value="9">Nine</li></ol><ul style="list-style-type: none"><li>bare</li></ul>""")))
        assertEquals(
            listOf("•|One|1", "null|more of one|1", "•|Two|1", "a.|inner|2", "4.|Four|1", "9.|Nine|1", "null|bare|1"),
            t.map { "${it.marker}|${it.plainText}|${it.level}" },
        )
    }

    @Test fun linksLeadToTheParagraphTheyMean() {
        val book = Epub.read(
            book(
                listOf(
                    "a.xhtml" to """<p>First.</p><p>Second with a note<a epub:type="noteref" href="notes.xhtml#n2">2</a> and <a href="https://example.org/x">a page</a>, <a href="#here">here</a>.</p><p>Third <a id="here"></a>place.</p>""",
                    "notes.xhtml" to """<p id="n1">One.</p><p id="n2">Two.</p>""",
                ),
                spine = { if (it == "notes.xhtml") "linear=\"no\"" else "" },
            ),
        )
        val runs = (book.chapters[0].blocks[1] as BookBlock.Text).runs
        val note = runs.single { it.text == "2" }
        assertEquals(1, note.script)
        assertEquals("the notes are part of the book", 1 to 1, book.target(note.link!!))
        assertEquals("https://example.org/x", runs.single { it.text == "a page" }.link)
        assertEquals(null, book.target("https://example.org/x"))
        assertEquals("a mark in the middle of a paragraph means that paragraph", 0 to 2, book.target(runs.single { it.text == "here" }.link!!))
    }

    @Test fun styleSheetsAreFollowed() {
        val css = """
            @import url("more.css");
            /* p { font-weight: bold } */
            body { font-size: 0.75em }
            .main { font-size: 80% } p.c, h2 { text-align: center }
            .i { font-style: italic } .b { font-weight: 700 }
            .quote > .i { font-weight: bold }
            .gone { display: none } .up { text-transform: uppercase }
            p:first-letter { font-weight: bold }
            @media print { .main { display: none } }
        """
        val t = texts(
            book(
                listOf("a.xhtml" to """<html><head><link rel="stylesheet" href="s.css"/><style>.r { text-align: right }</style></head><body class="x">""" +
                    """<p class="main">Plain <span class="i">slanted</span> <span class="b">heavy</span><sup>3</sup></p><p class="main c">middle</p><p class="gone">never</p><p class="main r up">end</p>""" +
                    """<div class="quote"><span class="i">both</span></div><p class="main"><span class="big">large</span></p><p class="main" hidden="">no</p></body></html>"""),
                listOf("s.css" to css, "more.css" to ".big { font-size: 1.5em }"),
            ),
        )
        assertEquals(listOf("Plain slanted heavy3", "middle", "END", "both", "large"), t.map { it.plainText })
        val first = t[0].runs
        assertTrue(first.single { it.text == "slanted" }.italic && first.single { it.text == "heavy" }.bold && first.single { it.text == "3" }.script == 1)
        assertTrue(!first[0].bold && first[0].size == 1f)
        assertEquals(listOf("START", "CENTER", "END", "START", "START"), t.map { it.align.name })
        assertTrue(t[3].runs.single().let { it.bold && it.italic })
        assertEquals("sizes count from what most of the book is written in", 1.5f, t[4].runs.single().size, 0.01f)
    }

    @Test fun spacesAreOneAcrossElements() {
        val t = texts(book(listOf("a.xhtml" to "<p>one <b> two</b>\n  <i>three </i> four<br/> five</p><p>\u66f8\u985e\n\u898b\u7a4d</p><pre>\n a\n   b\n</pre>")))
        assertEquals("one two three four\nfive", t[0].plainText)
        assertEquals("\u66f8\u985e\u898b\u7a4d", t[1].plainText)
        assertEquals(" a\n   b", t[2].plainText)
    }

    @Test fun tablesAreTables() {
        val blocks = Epub.read(book(listOf("a.xhtml" to """<table><tr><th>Name</th><th>Age</th></tr><tr><td><p>Ada</p></td><td><p>36</p></td></tr><tr><td colspan="2">Total</td></tr></table><table><tr><td><p>One cell.</p><p>Two paragraphs.</p></td></tr></table>"""))).chapters[0].blocks
        val table = blocks[0] as BookBlock.Table
        assertEquals(listOf("Name|Age", "Ada|36", "Total"), table.rows.map { r -> r.joinToString("|") { c -> c.runs.joinToString("") { it.text } } })
        assertTrue(table.rows[0].all { it.head && it.runs.all { r -> r.bold } } && table.rows[2][0].span == 2)
        assertEquals("a table that only frames text is text", listOf("One cell.", "Two paragraphs."), blocks.drop(1).map { it.plainText })
    }

    @Test fun titlesComeFromTheContents() {
        val nav = """<html><body><nav epub:type="toc"><ol><li><a href="a.xhtml">Chapter one</a></li><li><span>Part</span><ol><li><a href="b.xhtml#s">Section</a></li></ol></li></ol></nav></body></html>"""
        val b = Epub.read(book(listOf("a.xhtml" to "<p>text</p>", "b.xhtml" to "<h1>Own <br/>heading</h1><p>x</p><p id='s'>y</p>"), listOf("nav.xhtml" to nav)))
        assertEquals(listOf("Chapter one", "Own heading"), b.chapters.map { it.title.replace(Regex("\\s+"), " ") })
        assertEquals(listOf("Chapter one 0 0 0", "Section 1 2 1"), b.toc.map { "${it.title} ${it.chapter} ${it.block} ${it.depth}" })
    }

    @Test fun booksSoldForOneReaderSaySo() {
        fun locked(algorithm: String, uri: String): ByteArray {
            val plain = com.office.core.zip.ZipPackage.read(book(listOf("a.xhtml" to "<p>text</p>")))
            val out = java.io.ByteArrayOutputStream()
            val xml = """<encryption><enc:EncryptedData xmlns:enc="e"><enc:EncryptionMethod Algorithm="$algorithm"/><enc:CipherData><enc:CipherReference URI="$uri"/></enc:CipherData></enc:EncryptedData></encryption>"""
            com.office.core.zip.ZipPackage.write(out, plain.entries.toList() + ("META-INF/encryption.xml" to xml.toByteArray()))
            return out.toByteArray()
        }
        val error = runCatching { Epub.read(locked("http://www.w3.org/2001/04/xmlenc#aes128-cbc", "OEBPS/a.xhtml")) }.exceptionOrNull()
        assertTrue("$error", error is com.office.core.epub.ProtectedBookException)
        assertEquals("text", texts(locked("http://www.idpf.org/2008/embedding", "OEBPS/font.otf")).single().plainText)
    }

    @Test fun aBookOnThePhoneIsReadPieceByPiece() {
        val file = java.io.File.createTempFile("book", ".epub")
        file.writeBytes(fixture("book.epub"))
        val b = Epub.read(file)
        val whole = Epub.read(fixture("book.epub"))
        assertEquals(whole.chapters, b.chapters)
        val image = b.chapters.flatMap { it.blocks }.filterIsInstance<BookBlock.Image>().first()
        org.junit.Assert.assertArrayEquals(whole.resource(image.path), b.stream(image.path)!!.use { it.readBytes() })
        // One whose list of files is cut off is read from its start.
        file.writeBytes(fixture("book.epub").let { it.copyOf(it.size - 30) })
        assertEquals("The Inkwell Sampler", Epub.read(file).title)
        file.delete()
    }

    @Test fun coversAreFound() {
        val png = "cover.png" to "picture"
        fun cover(files: List<Pair<String, String>>, more: List<Pair<String, String>>, metadata: String = ""): String? {
            val f = java.io.File.createTempFile("cover", ".epub").apply { writeBytes(book(files, more, metadata = metadata)) }
            return Epub.cover(f)?.decodeToString().also { f.delete() }
        }
        assertEquals("by its name", "picture", cover(listOf("a.xhtml" to "<p>x</p>"), listOf("img/cover.png" to "picture")))
        assertEquals("by its number", "other", cover(listOf("a.xhtml" to "<p>x</p>"), listOf("img/1.png" to "other", png), """<meta name="cover" content="i1"/>"""))
        assertEquals(null, cover(listOf("a.xhtml" to "<p>x</p>"), listOf("img/1.png" to "other")))
    }

    @Test fun epub3() = check("book.epub")

    @Test fun epub2() = check("book-epub2.epub")
}
