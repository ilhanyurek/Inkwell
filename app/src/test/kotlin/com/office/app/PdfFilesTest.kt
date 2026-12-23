package com.office.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.tools.PdfOps
import com.office.app.ui.pdf.MarkupKind
import com.office.app.ui.pdf.PageBox
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PdfLock
import com.office.app.ui.pdf.PdfMarks
import com.office.app.ui.pdf.PdfTools
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** What the PDF tools leave in the files they write: protection, forms, bookmarks, links, and nothing of removed pages. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfFilesTest {

    private val dir = File(System.getProperty("user.dir"), "build/pdf").apply { mkdirs() }

    private fun file(name: String) = File(dir, name).apply { delete() }

    /**
     * Four pages that take size, fonts and turn from the page tree, with a form, bookmarks, links, names, page numbers
     * and a structure. Whatever belongs to page n holds the word "wordN".
     */
    private fun book(name: String = "book.pdf"): File = file(name).also { out ->
        PDDocument().use { doc ->
            val root = doc.documentCatalog.cosObject.getCOSDictionary(COSName.PAGES)
            val pages = (1..4).map { n ->
                PDPage(PDRectangle(300f, 400f)).also { page ->
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 20f)
                        cs.newLineAtOffset(40f, 300f)
                        cs.showText("Page word$n")
                        cs.endText()
                    }
                }
            }
            root.setItem(COSName.RESOURCES, pages[0].cosObject.getDictionaryObject(COSName.RESOURCES))
            root.setItem(COSName.MEDIA_BOX, PDRectangle(300f, 400f))
            pages.forEach { p -> listOf(COSName.RESOURCES, COSName.MEDIA_BOX, COSName.CROP_BOX).forEach { p.cosObject.removeItem(it) } }

            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 12 Tf 0 g"
            val person = PDNonTerminalField(form).apply { partialName = "person" }
            person.children = pages.mapIndexed { i, page ->
                PDTextField(form).apply {
                    partialName = "field${i + 1}"
                    widgets[0].rectangle = PDRectangle(40f, 200f, 150f, 24f)
                    widgets[0].page = page
                    page.annotations = page.annotations + widgets[0]
                }
            }
            form.fields = listOf(person)
            pages.indices.forEach { i -> (form.getField("person.field${i + 1}") as PDTextField).value = "Value word${i + 1}" }

            fun to(i: Int) = PDPageXYZDestination().apply { page = pages[i]; top = 380 }
            doc.documentCatalog.cosObject.setItem(COSName.NAMES, COSDictionary().apply {
                setItem(COSName.DESTS, COSDictionary().apply {
                    setItem(COSName.NAMES, COSArray().apply {
                        (1..4).forEach { add(COSString("place$it")); add(to(it - 1).cosObject) }
                    })
                })
                setItem(COSName.EMBEDDED_FILES, COSDictionary().apply { setItem(COSName.NAMES, COSArray().apply { add(COSString("attached")); add(COSString("attachment")) }) })
            })
            fun item(title: String, i: Int) = PDOutlineItem().apply { this.title = title; destination = to(i) }
            doc.documentCatalog.documentOutline = PDDocumentOutline().apply {
                addLast(item("One word1", 0))
                addLast(item("Two", 1).apply { addLast(item("Two and a half word3", 2)); openNode() })
                addLast(PDOutlineItem().apply { title = "Four word4"; destination = PDNamedDestination("place4") })
                openNode()
            }
            fun link(page: Int, y: Float, set: PDAnnotationLink.() -> Unit) = PDAnnotationLink().apply { rectangle = PDRectangle(40f, y, 100f, 20f); set() }.also { pages[page].annotations = pages[page].annotations + it }
            link(0, 150f) { destination = to(1) }
            link(0, 120f) { action = PDActionGoTo().apply { destination = PDNamedDestination("place3") } }
            link(0, 90f) { action = PDActionURI().apply { uri = "https://example.com/" } }
            link(2, 90f) { destination = to(0) }

            val document = COSDictionary().apply { setName(COSName.S, "Document") }
            document.setItem(COSName.K, COSArray().apply {
                pages.forEachIndexed { i, page ->
                    add(COSDictionary().apply {
                        setName(COSName.S, "P")
                        setItem(COSName.P, document)
                        setItem(COSName.PG, page)
                        setItem(COSName.K, COSInteger.ZERO)
                        setString(COSName.ALT, "Described word${i + 1}")
                    })
                }
            })
            doc.documentCatalog.cosObject.setItem(COSName.STRUCT_TREE_ROOT, COSDictionary().apply { setName(COSName.TYPE, "StructTreeRoot"); setItem(COSName.K, document) })
            doc.documentCatalog.cosObject.setItem(COSName.PAGE_LABELS, COSDictionary().apply {
                setItem(COSName.NUMS, COSArray().apply {
                    add(COSInteger.ZERO); add(COSDictionary().apply { setName(COSName.S, "r") })
                    add(COSInteger.TWO); add(COSDictionary().apply { setName(COSName.S, "D") })
                })
            })
            doc.save(out)
        }
    }

    /** Every text and every stream in the file, whether something leads there or not. */
    private fun everything(file: File): String = PDDocument.load(file).use { doc ->
        val out = StringBuilder()
        fun walk(o: Any?) {
            when (o) {
                is COSString -> out.append(o.string).append('\n')
                is COSArray -> (0 until o.size()).forEach { walk(o.get(it)) }
                is COSDictionary -> {
                    o.keySet().forEach { walk(o.getItem(it)) }
                    if (o is COSStream) out.append(o.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1)).append('\n')
                }
            }
        }
        doc.document.objects.forEach { walk(it.`object`) }
        out.toString()
    }

    private fun texts(doc: PDDocument) = (1..doc.numberOfPages).map { n -> PDFTextStripper().apply { startPage = n; endPage = n }.getText(doc).trim() }

    // --- pages ----------------------------------------------------------------------------------------------

    @Test
    fun nothingOfARemovedPageStaysInTheFile() {
        val source = book()
        assertTrue("contents, field, its look and the structure of page 2", Regex("word2").findAll(everything(source)).count() >= 4)
        val cut = file("removed.pdf")
        PDDocument.load(source).use { doc -> PdfMarks.delete(doc, listOf(1)); doc.save(cut) }
        assertFalse("nothing of page 2", everything(cut).contains("word2"))
        PDDocument.load(cut).use { doc ->
            assertEquals(listOf("Page word1", "Page word3", "Page word4"), texts(doc))
            assertEquals("size from the page tree", 300f, doc.getPage(1).mediaBox.width, 0f)
            val form = doc.documentCatalog.acroForm
            assertNull(form.getField("person.field2"))
            assertEquals("Value word3", form.getField("person.field3").valueAsString)
            assertEquals(listOf("i", "1", "2"), doc.documentCatalog.pageLabels.labelsByPageIndices.toList())
            assertEquals("links to page 3 and to the web are left", 2, doc.getPage(0).annotations.count { it.subtype == "Link" })
        }
        val outline = runBlocking { PdfTools.outline(cut) }
        // The one that led to page 2 has another below it, so it stays and leads there.
        assertEquals(listOf("One word1" to 0, "Two" to 1, "Two and a half word3" to 1, "Four word4" to 2), outline.map { it.title to it.page })
        PDDocument.load(cut).use { doc ->
            assertEquals("three on top and one below an open one", 4, doc.documentCatalog.documentOutline.openCount)
            PdfMarks.delete(doc, listOf(1))
            doc.save(cut)
        }
        assertEquals(listOf("One word1" to 0, "Four word4" to 1), runBlocking { PdfTools.outline(cut) }.map { it.title to it.page })
    }

    @Test
    fun aPartOfADocumentHasItsPagesWithFontsAndFieldsAndNothingElse() = runBlocking {
        val part = file("part.pdf")
        PdfOps.extractPages(book(), listOf(2), part)
        val left = everything(part)
        for (other in listOf("word1", "word2", "word4", "attachment")) assertFalse("no $other", left.contains(other))
        PDDocument.load(part).use { doc ->
            assertEquals(listOf("Page word3"), texts(doc))
            assertEquals("Value word3", doc.documentCatalog.acroForm.getField("person.field3").valueAsString)
            assertEquals("the link to page 1 is gone", 0, doc.getPage(0).annotations.count { it.subtype == "Link" })
        }
    }

    @Test
    fun splittingGivesEveryPageOnceInOrder() = runBlocking {
        val target = File(dir, "split").apply { deleteRecursively(); mkdirs() }
        for ((every, expected) in listOf(1 to listOf("1", "2", "3", "4"), 3 to listOf("123", "4"), 4 to listOf("1234"))) {
            target.listFiles()?.forEach { it.delete() }
            val parts = PdfOps.split(book(), every, target)
            assertEquals(expected, parts.map { f -> PDDocument.load(f).use { d -> texts(d).joinToString("") { it.takeLast(1) } } })
            assertEquals("no leftovers", parts.size, target.listFiles()!!.size)
        }
    }

    @Test
    fun pagesCanBeRepeatedTurnedAndPutBetweenEmptyOnes() = runBlocking {
        val out = file("organized.pdf")
        PdfOps.organize(book(), listOf(3, 0, -1, 3, 2).map { PdfOps.PageSpec(it, if (it == 3) 90 else 0) }, out)
        PDDocument.load(out).use { doc ->
            assertEquals(listOf("Pageword4", "Pageword1", "", "Pageword4Valueword4", "Pageword3"), texts(doc).map { it.replace(Regex("\\s"), "") })
            assertEquals(listOf(90, 0, 0, 90, 0), doc.pages.map { it.rotation })
            assertEquals(300f to 400f, doc.getPage(2).mediaBox.let { it.width to it.height })
            assertEquals("the field stays with the first of the two", 1, doc.getPage(0).annotations.count { it.subtype == "Widget" })
            assertEquals(0, doc.getPage(3).annotations.count { it.subtype == "Widget" })
            assertNull("page 2 is gone, and so is its field", doc.documentCatalog.acroForm.getField("person.field2"))
        }
        assertFalse(everything(out).contains("word2"))
    }

    // --- protection -----------------------------------------------------------------------------------------

    @Test
    fun signaturesStandUprightWhicheverWayAPageIsTurned() = runBlocking {
        // Four quarters in four shades, to tell which side is up.
        val picture = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply {
            for (x in 0 until 80) for (y in 0 until 40) setPixel(x, y, if (y < 20) (if (x < 40) Color.BLACK else Color.rgb(70, 70, 70)) else if (x < 40) Color.rgb(140, 140, 140) else Color.rgb(210, 210, 210))
        }
        for (rotation in listOf(0, 90, 180, 270)) {
            val f = file("signed_$rotation.pdf")
            PDDocument().use { doc -> doc.addPage(PDPage(PDRectangle(300f, 400f)).also { it.rotation = rotation }); doc.save(f) }
            PdfTools.stampImage(f, 0, PagePoint(0.2f, 0.2f), PagePoint(0.6f, 0.4f), picture)
            val shown = PDDocument.load(f).use { PDFRenderer(it).renderImage(0, 1f) }
            fun shade(x: Float, y: Float) = Color.green(shown.getPixel((x * shown.width).toInt(), (y * shown.height).toInt()))
            assertEquals("turned by $rotation", listOf(0, 70, 140, 210), listOf(shade(0.3f, 0.25f), shade(0.5f, 0.25f), shade(0.3f, 0.35f), shade(0.5f, 0.35f)).map { (it + 5) / 10 * 10 })
            assertEquals("nothing beside it", 255, shade(0.15f, 0.3f))
            assertEquals("nothing below it", 255, shade(0.4f, 0.45f))
        }
    }

    @Test
    fun aProtectedFileKeepsBothPasswordsAndWhatTheyAllow() {
        for ((bits, aes) in listOf(40 to false, 128 to false, 128 to true, 256 to true)) {
            val what = "$bits bits, AES $aes"
            val locked = file("locked-$bits-$aes.pdf")
            PDDocument.load(book()).use { doc ->
                val may = AccessPermission().apply { setCanPrint(false); setCanExtractContent(false) }
                doc.protect(StandardProtectionPolicy("owner", "user", may).apply { encryptionKeyLength = bits; isPreferAES = aes })
                doc.save(locked)
            }
            val plain = file("plain.pdf")
            assertThrows(InvalidPasswordException::class.java) { PdfLock.open(locked, "wrong", plain) }
            val lock = PdfLock.open(locked, "user", plain)
            assertNotNull(what, lock)
            PDDocument.load(plain).use { assertFalse(it.isEncrypted) }
            // Changed as the viewer does it, then saved.
            runBlocking { PdfTools.editPages(plain) { PdfMarks.addMarkup(it, 0, MarkupKind.HIGHLIGHT, listOf(PageBox(0.1f, 0.2f, 0.5f, 0.3f)), 0xFFE066, "Marked") } }
            val again = file("again-$bits-$aes.pdf")
            lock!!.write(plain, again)
            assertThrows("$what: opens without a password", InvalidPasswordException::class.java) { PDDocument.load(again).close() }
            assertFalse("$what: readable text", again.readText(Charsets.ISO_8859_1).contains("Marked"))
            for (password in listOf("user", "owner")) PDDocument.load(again, password).use { doc ->
                assertEquals("$what: $password", listOf("Page word1", "Page word2", "Page word3", "Page word4"), texts(doc))
                assertEquals("Marked", doc.getPage(0).annotations.first { it.subtype == "Highlight" }.contents)
                assertEquals("$what: $password may print", password == "owner", doc.currentAccessPermission.canPrint())
            }
        }
    }

    @Test
    fun aFileThatOnlyRestrictsWhatMayBeDoneKeepsItsRestrictions() {
        val locked = file("restricted.pdf")
        PDDocument.load(book()).use { doc ->
            doc.protect(StandardProtectionPolicy("owner", "", AccessPermission().apply { setCanModify(false) }).apply { encryptionKeyLength = 128 })
            doc.save(locked)
        }
        val lock = PDDocument.load(locked).use { PdfLock.of(it, "") }!!
        val plain = file("plain2.pdf")
        locked.copyTo(plain)
        runBlocking { PdfTools.rotate(plain, 0, 90) }
        val again = file("restricted-again.pdf")
        lock.write(plain, again)
        PDDocument.load(again).use { doc ->
            assertTrue(doc.isEncrypted)
            assertFalse(doc.currentAccessPermission.canModify())
            assertEquals(90, doc.getPage(0).rotation)
        }
        PDDocument.load(again, "owner").use { assertTrue(it.currentAccessPermission.canModify()) }
        // Without a change the file goes out as it came.
        lock.write(locked, again)
        assertTrue(locked.readBytes().contentEquals(again.readBytes()))
    }
}
