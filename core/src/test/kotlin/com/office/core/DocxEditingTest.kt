package com.office.core

import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxTable
import com.office.core.docx.DocxWriter
import com.office.core.text.Alignment
import com.office.core.text.CharStyle
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.RichText
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Word files that are changed in the editor: what was not touched has to stay as it was. */
class DocxEditingTest {
    private val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val rels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    private fun pkg(body: String, styles: String? = null, numbering: String? = null, root: String = """<w:document xmlns:w="$w" xmlns:r="$rels">""", folder: String = "word"): ZipPackage {
        val parts = LinkedHashMap<String, ByteArray>()
        fun put(path: String, text: String) { parts[path] = ("""<?xml version="1.0" encoding="UTF-8"?>$text""").toByteArray() }
        val p = root.removePrefix("<").substringBefore(':')
        put("[Content_Types].xml", """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/$folder/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""")
        put("_rels/.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r1" Type="$rels/officeDocument" Target="$folder/document.xml"/></Relationships>""")
        put("$folder/document.xml", "$root<$p:body>$body<$p:sectPr/></$p:body></$p:document>")
        val related = listOfNotNull(styles?.let { "styles" to "look.xml" }, numbering?.let { "numbering" to "lists.xml" })
        put("$folder/_rels/document.xml.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${related.withIndex().joinToString("") { (i, r) -> """<Relationship Id="s$i" Type="$rels/${r.first}" Target="${r.second}"/>""" }}</Relationships>""")
        styles?.let { put("$folder/look.xml", """<w:styles xmlns:w="$w">$it</w:styles>""") }
        numbering?.let { put("$folder/lists.xml", """<w:numbering xmlns:w="$w">$it</w:numbering>""") }
        return ZipPackage(parts)
    }

    private fun save(pkg: ZipPackage, change: (RichText) -> RichText = { it }): ZipPackage {
        val doc = DocxReader.read(pkg)
        val out = ByteArrayOutputStream()
        DocxWriter.write(change(RichText.fromDocument(doc)).toDocument(embeds = doc.embeds), out, pkg)
        return ZipPackage.read(out.toByteArray())
    }

    private fun body(pkg: ZipPackage): String = String(pkg.bytes(DocxReader.mainPart(pkg))!!).also { XmlParser.parse(it) }.substringAfter("body>").substringBeforeLast("<w:sectPr/>").replace(" xml:space=\"preserve\"", "")

    private fun unchanged(body: String, styles: String? = null, numbering: String? = null) = assertEquals(body, body(save(pkg(body, styles, numbering))))

    private fun run(text: String, props: String = "") = "<w:r>${if (props.isEmpty()) "" else "<w:rPr>$props</w:rPr>"}<w:t>$text</w:t></w:r>"

    private val lists = """<w:abstractNum w:abstractNumId="4"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl><w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:pStyle w:val="Sub"/><w:lvlText w:val="%1.%2"/></w:lvl></w:abstractNum><w:num w:numId="3"><w:abstractNumId w:val="4"/></w:num>"""

    @Test fun lineBreaksTrackedChangesFieldsAndMarksStay() {
        unchanged("""<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="3"/></w:numPr></w:pPr><w:r><w:t>one</w:t><w:br/><w:t>still one</w:t></w:r></w:p>""", numbering = lists)
        unchanged("""<w:p>${run("a ")}<w:ins w:id="1" w:author="B">${run("new")}</w:ins><w:del w:id="2" w:author="B"><w:r><w:delText>old</w:delText></w:r></w:del>${run(" z")}</w:p>""")
        unchanged("""<w:bookmarkStart w:id="5" w:name="x"/><w:p>${run("a")}</w:p><w:bookmarkEnd w:id="5"/>""")
        unchanged("""<w:p>${run("a")}</w:p><w:bookmarkStart w:id="5" w:name="x"/><w:tbl><w:tr><w:tc><w:p/></w:tc></w:tr></w:tbl><w:bookmarkEnd w:id="5"/><w:p></w:p>""")
        unchanged("""<w:p><w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:fldChar w:fldCharType="separate"/></w:r>${run("3")}<w:r><w:fldChar w:fldCharType="end"/></w:r></w:p>""")
        unchanged("""<w:p><w:pPr><w:sectPr><w:pgSz w:w="100"/></w:sectPr></w:pPr>${run("a")}</w:p><w:p>${run("b")}</w:p>""")
        // Symbols of picture fonts keep their font, and a run with a page break in front of its text can still be typed into.
        unchanged("""<w:p><w:r><w:sym w:font="Wingdings" w:char="F0FC"/></w:r>${run(" done")}</w:p>""")
        val mixed = DocxReader.read(pkg("""<w:p><w:r><w:br w:type="page"/><w:t>Chapter</w:t></w:r></w:p>"""))
        assertEquals("Chapter", mixed.paragraphs[0].runs.last().text)
        assertEquals("", mixed.embeds.values.single().label)
    }

    @Test fun trackedAndHiddenPartsAreNotShown() {
        val doc = DocxReader.read(pkg("""<w:p>${run("a")}<w:del w:id="2"><w:r><w:delText>old</w:delText></w:r></w:del><w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r><w:r><w:commentReference w:id="0"/></w:r></w:p>"""))
        assertTrue(doc.embeds.values.all { it.label == DocxReader.MARKER_LABEL })
        val notes = DocxReader.read(pkg("""<w:p>${run("a")}<w:r><w:footnoteReference w:id="2"/></w:r>${run("b")}<w:r><w:footnoteReference w:id="3"/></w:r></w:p>"""))
        assertEquals(listOf("¹", "²"), notes.embeds.values.map { it.label })
    }

    @Test fun halvesWithoutTheOtherHalfAreNotWritten() {
        val field = """<w:p>${run("a")}<w:bookmarkStart w:id="5" w:name="x"/><w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>DATE</w:instrText></w:r><w:r><w:fldChar w:fldCharType="separate"/></w:r>${run("today")}<w:r><w:fldChar w:fldCharType="end"/></w:r><w:bookmarkEnd w:id="5"/>${run("z")}</w:p>"""
        val cut = body(save(pkg(field)) { m -> val at = m.text.indexOf("day"); m.replace(at, m.text.indexOf("z"), "", CharStyle.PLAIN) })
        assertFalse(cut, "fldChar" in cut || "instrText" in cut || "bookmark" in cut)
        assertTrue(cut, "toz" in cut)
        // Two containers of a different kind that lose their inner halves do not get closed crosswise.
        val two = """<w:p><w:ins w:id="1">${run("a")}</w:ins><w:smartTag w:element="x">${run("b")}</w:smartTag></w:p>"""
        val joined = body(save(pkg(two)) { m -> m.replace(m.text.indexOf('a') + 1, m.text.indexOf('b'), "", CharStyle.PLAIN) })
        assertEquals("""<w:p>${run("ab")}</w:p>""", joined)
    }

    @Test fun textTypedAtTheEdgeOfAContentControlStaysInItsParagraph() {
        val sdt = """<w:sdt><w:sdtPr/><w:sdtContent><w:p>${run("inside")}</w:p></w:sdtContent></w:sdt><w:p>${run("behind")}</w:p>"""
        unchanged(sdt)
        assertEquals("""<w:sdt><w:sdtPr/><w:sdtContent><w:p>${run("xinside")}</w:p></w:sdtContent></w:sdt><w:p>${run("behind")}</w:p>""",
            body(save(pkg(sdt)) { it.replace(0, 0, "x", CharStyle.PLAIN) }))
    }

    @Test fun eachNewListStartsAtOne() {
        val text = listOf("a", "b", "gap", "c").joinToString("") { "<w:p>${run(it)}</w:p>" }
        val saved = save(pkg(text, numbering = lists)) { it.toggleList(0, 3, ListType.NUMBERED).toggleList(8, 8, ListType.NUMBERED) }
        val doc = DocxReader.read(saved)
        val labels = DocxFormatting(saved).listLabels(RichText.fromDocument(doc).paras)
        assertEquals(listOf("1.", "2.", null, "1."), labels.map { it?.text })
        // Once more, with the numbers that are there now.
        val again = save(saved) { it.toggleList(6, 6, ListType.BULLET) }
        val ids = XmlParser.parse(again.bytes(DocxReader.part(again, "numbering"))!!).children("num").map { it.attr("numId") }
        assertEquals(ids.distinct(), ids)
        assertEquals(listOf("1.", "2.", "•", "1."), DocxFormatting(again).listLabels(RichText.fromDocument(DocxReader.read(again)).paras).map { it?.text })
    }

    private val styles = """<w:style w:type="paragraph" w:default="1" w:styleId="Standard"><w:name w:val="Normal"/></w:style>
        <w:style w:type="paragraph" w:styleId="ListParagraph"><w:name w:val="List Paragraph"/><w:pPr><w:ind w:left="720"/></w:pPr></w:style>
        <w:style w:type="paragraph" w:styleId="Head"><w:name w:val="heading 1"/><w:pPr><w:numPr><w:numId w:val="3"/></w:numPr><w:jc w:val="center"/></w:pPr><w:rPr><w:b/></w:rPr></w:style>
        <w:style w:type="paragraph" w:styleId="Sub"><w:name w:val="heading 2"/><w:basedOn w:val="Head"/><w:pPr><w:numPr><w:numId w:val="3"/></w:numPr></w:pPr></w:style>
        <w:style w:type="paragraph" w:styleId="Dots"><w:name w:val="Dots"/><w:pPr><w:numPr><w:numId w:val="3"/></w:numPr></w:pPr></w:style>""".trimIndent()

    private fun styled(id: String, text: String, props: String = "") = """<w:p><w:pPr><w:pStyle w:val="$id"/>$props</w:pPr>${run(text)}</w:p>"""

    @Test fun numbersComeFromTheStylesThatHaveThem() {
        val body = styled("Head", "One") + styled("Sub", "One one") + styled("ListParagraph", "text") + styled("Dots", "item") +
            styled("Head", "Without", """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="0"/></w:numPr>""")
        unchanged(body, styles, lists)
        val p = pkg(body, styles, lists)
        val m = RichText.fromDocument(DocxReader.read(p))
        assertEquals(listOf(ListType.NONE, ListType.NONE, ListType.NONE, ListType.NUMBERED, ListType.NONE), m.paras.map { it.list })
        assertEquals(listOf("1.", "1.1", null, "2.", null), DocxFormatting(p).listLabels(m.paras).map { it?.text })
    }

    @Test fun whatTheStyleSaysCanBeSwitchedOff() {
        val p = pkg(styled("Head", "Title") + styled("Head", "Left", """<w:jc w:val="left"/>"""), styles, lists)
        val f = DocxFormatting(p)
        val m = RichText.fromDocument(DocxReader.read(p))
        assertEquals(listOf(Alignment.CENTER, Alignment.START), m.paras.map { f.paraLook(it).alignment })
        assertTrue(f.shows(m.paras[0], m.styleAt(0), InlineAttr.BOLD))
        val changed = m.toggleInline(0, 5, InlineAttr.BOLD, f).setAlignment(0, 0, Alignment.START, f)
        assertFalse(f.shows(changed.paras[0], changed.styleAt(0), InlineAttr.BOLD))
        assertEquals(Alignment.START, f.paraLook(changed.paras[0]).alignment)
        val saved = body(save(p) { changed })
        assertTrue(saved, """<w:jc w:val="left"/></w:pPr><w:r><w:rPr><w:b w:val="0"/></w:rPr><w:t>Title""" in saved)
        // And on again, without a trace.
        val back = changed.toggleInline(0, 5, InlineAttr.BOLD, f).setAlignment(0, 0, Alignment.CENTER, f)
        assertTrue(f.shows(back.paras[0], back.styleAt(0), InlineAttr.BOLD))
        assertFalse("""w:val="left"""" in body(save(p) { back }).substringBefore("Left").substringBefore("Title"))
    }

    @Test fun headingsAreDefinedWhereADocumentHasNoStyles() {
        val saved = save(pkg("<w:p>${run("Title")}</w:p>")) { it.setParagraphStyle(0, 0, ParagraphStyle.HEADING1) }
        assertTrue(DocxFormatting(saved).hasStyle("Heading1"))
        assertEquals(ParagraphStyle.HEADING1, DocxReader.read(saved).paragraphs[0].style)
        // With styles whose own "Normal" has another name.
        val own = save(pkg("<w:p>${run("Title")}</w:p>", styles.lines().take(2).joinToString(""))) { it.setParagraphStyle(0, 0, ParagraphStyle.HEADING3) }
        assertTrue("""<w:basedOn w:val="Standard"/>""" in String(own.bytes("word/look.xml")!!))
    }

    @Test fun otherPrefixesAndFoldersWork() {
        val p = pkg("""<x:p><x:r><x:t>Hello</x:t></x:r></x:p>""", root = """<x:document xmlns:x="$w">""", folder = "doc")
        val saved = save(p) { it.replace(5, 5, " there", CharStyle(bold = true)) }
        val root = XmlParser.parse(saved.bytes("doc/document.xml")!!)
        assertEquals(w, root.attributes["xmlns:w"])
        assertEquals("Hello there", DocxReader.read(saved).paragraphs[0].text)
    }

    @Test fun macrosGoWhenTheFormatHasNone() {
        val base = pkg("<w:p>${run("a")}</w:p>")
        val types = String(base.bytes("[Content_Types].xml")!!).replace("application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml", "application/vnd.ms-word.document.macroEnabled.main+xml")
        val p = ZipPackage(LinkedHashMap(base.entries).apply { put("[Content_Types].xml", types.toByteArray()) })
        fun typeFor(extension: String?): String {
            val out = ByteArrayOutputStream()
            DocxWriter.write(DocxReader.read(p), out, p, extension)
            return String(ZipPackage.read(out.toByteArray()).bytes("[Content_Types].xml")!!)
        }
        assertTrue("wordprocessingml.document.main" in typeFor("docx"))
        assertTrue("macroEnabled" in typeFor("docm") && "macroEnabled" in typeFor(null))
    }

    @Test fun newDocumentsSpeakTheLanguageOfTheirWriter() {
        fun make(language: String?, text: String): Pair<String, String> {
            val out = ByteArrayOutputStream()
            DocxWriter.write(TextDocument(listOf(Paragraph(listOf(TextRun(text, bold = true))))), out, language = language)
            val z = ZipPackage.read(out.toByteArray())
            return String(z.bytes("word/styles.xml")!!) to String(z.bytes("word/document.xml")!!)
        }
        val (us, letter) = make("en-US", "Hi")
        assertTrue("""<w:lang w:val="en-US"/>""" in us && """w:w="12240" w:h="15840"""" in letter && "bidi" !in letter)
        val (_, arabic) = make("ar-EG", "مرحبا")
        assertTrue("<w:bidi/>" in arabic && "<w:bCs/>" in arabic && "<w:rtl/>" in arabic && """w:w="11906"""" in arabic)
        assertFalse("w:lang" in make(null, "a").first)
    }

    private fun table(cell: String) = """<w:tbl xmlns:w="$w"><w:tr><w:tc><w:tcPr/>$cell</w:tc></w:tr></w:tbl>"""
    private fun cell(xml: String): XmlElement = XmlParser.parse(xml).child("tr")!!.child("tc")!!

    @Test fun editingACellKeepsWhatIsNextToTheChange() {
        val xml = table("""<w:p>${run("Total: ")}${run("100", "<w:b/>")}<w:r><w:drawing/></w:r></w:p>""")
        assertEquals(listOf(listOf("Total: 100")), DocxTable.rows(xml))
        val changed = DocxTable.setCellText(xml, 0, 0, "Total: 250")
        assertEquals("Total: 250", DocxTable.rows(changed)[0][0])
        val runs = cell(changed).descendants("r")
        assertEquals(listOf("Total: ", "250", ""), runs.map { r -> r.child("t")?.text().orEmpty() })
        assertTrue(runs[1].path("rPr", "b") != null && runs[2].child("drawing") != null)

        // A cell with a form field: the text goes into it.
        val form = table("""<w:p><w:sdt><w:sdtContent>${run("Name")}</w:sdtContent></w:sdt></w:p>""")
        assertEquals("Ada", cell(DocxTable.setCellText(form, 0, 0, "Ada")).descendants("sdtContent").single().text())
        // Links stay as long as only the text around them changes.
        val link = table("""<w:p>${run("see ")}<w:hyperlink w:anchor="a">${run("here")}</w:hyperlink></w:p>""")
        assertTrue(cell(DocxTable.setCellText(link, 0, 0, "look here")).descendants("hyperlink").isNotEmpty())
        val typed = DocxTable.setCellText(link, 0, 0, "see there")
        assertEquals("see there", DocxTable.rows(typed)[0][0])
        // Tabs and several paragraphs come out as they are.
        val two = table("""<w:p><w:r><w:t>a</w:t><w:tab/><w:t>b</w:t></w:r></w:p><w:p>${run("c")}</w:p>""")
        assertEquals("a\tb\nc", DocxTable.rows(two)[0][0])
        assertEquals(1, cell(DocxTable.setCellText(two, 0, 0, "a\tb")).children("p").size)
        assertEquals("", DocxTable.rows(DocxTable.setCellText(two, 0, 0, ""))[0][0])
    }

    @Test fun newRowsLookLikeTheirNeighboursButStartEmpty() {
        val xml = """<w:tbl xmlns:w="$w" xmlns:w14="x"><w:tr w14:paraId="1"><w:tc><w:p><w:bookmarkStart w:id="1"/>${run("a", "<w:sz w:val=\"18\"/>")}<w:r><w:drawing/></w:r></w:p></w:tc></w:tr></w:tbl>"""
        val more = DocxTable.insertRow(xml, 1, 0)
        assertEquals(listOf(listOf("a"), listOf("")), DocxTable.rows(more))
        val row = XmlParser.parse(more).children("tr")[1]
        assertNull(row.attr("paraId"))
        assertTrue(row.descendants("drawing").isEmpty() && row.descendants("bookmarkStart").isEmpty())
        val typed = XmlParser.parse(DocxTable.setCellText(more, 1, 0, "b")).children("tr")[1]
        assertEquals("18", typed.descendants("r").single().path("rPr", "sz")?.attr("val"))
    }

    @Test fun twoDocumentsCanBeWrittenAtOnce() {
        val a = pkg(styled("Head", "A"), styles, lists)
        val b = pkg("<w:p>${run("B")}</w:p>")
        val threads = List(4) { n ->
            Thread {
                repeat(40) {
                    val doc = DocxReader.read(if (n % 2 == 0) a else b)
                    val out = ByteArrayOutputStream()
                    DocxWriter.write(doc.copy(paragraphs = doc.paragraphs.map { it.copy(style = ParagraphStyle.HEADING1) }), out, if (n % 2 == 0) a else b)
                    val id = Regex("""pStyle w:val="(\w+)"""").find(String(ZipPackage.read(out.toByteArray()).bytes("word/document.xml")!!))!!.groupValues[1]
                    if (id != if (n % 2 == 0) "Head" else "Heading1") wrong += id
                }
            }.apply { start() }
        }
        threads.forEach { it.join() }
        assertEquals(emptyList<String>(), wrong.toList())
    }

    private val wrong = java.util.Collections.synchronizedList(ArrayList<String>())
}
