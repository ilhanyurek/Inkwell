package com.office.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.tools.PdfOps
import com.office.app.ui.pdf.FieldChoice
import com.office.app.ui.pdf.FieldType
import com.office.app.ui.pdf.FormField
import com.office.app.ui.pdf.InkStyle
import com.office.app.ui.pdf.MarkupKind
import com.office.app.ui.pdf.PageBox
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PdfLook
import com.office.app.ui.pdf.PdfMarks
import com.office.app.ui.pdf.PdfTools
import com.office.app.ui.pdf.StampKind
import com.office.app.ui.pdf.StampSpec
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Forms are filled in with any letters, and what they hold is seen on the pages, like the stamps of other apps. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfFormsTest {

    private val dir = File(System.getProperty("user.dir"), "build/pdf").apply { mkdirs() }

    private fun file(name: String) = File(dir, name).apply { delete() }

    private fun name(s: String) = COSName.getPDFName(s)

    /** A form as other programs make them: hardly any field has a look of its own. */
    private fun form(target: File): File = target.also { out ->
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(400f, 500f))
            doc.addPage(page)
            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(name("Helv"), PDType1Font.HELVETICA) }
            form.defaultAppearance = "/Helv 12 Tf 0 g"
            val fields = ArrayList<PDField>()
            fun <T : PDTerminalField> T.at(called: String, vararg tops: Float, width: Float = 200f, height: Float = 24f): T = apply {
                partialName = called
                val boxes = tops.map { y -> PDAnnotationWidget().apply { rectangle = PDRectangle(40f, y, width, height); this.page = page; cosObject.setItem(name("MK"), COSDictionary().apply { setItem(name("BC"), COSArray().apply { add(com.tom_roush.pdfbox.cos.COSFloat(0.5f)) }) }) } }
                widgets = boxes
                page.annotations = page.annotations + boxes
                fields += this
            }
            PDTextField(form).at("name", 440f)
            PDTextField(form).at("notes", 360f, height = 60f).isMultiline = true
            PDTextField(form).at("code", 330f).maxLen = 5
            PDTextField(form).at("secret", 300f).isPassword = true
            PDComboBox(form).at("country", 270f).setOptions(listOf("TR", "DE"), listOf("Türkiye", "Almanya"))
            PDListBox(form).at("languages", 200f, height = 60f).apply { isMultiSelect = true; setOptions(listOf("Türkçe", "English", "Deutsch")) }
            PDCheckBox(form).at("agree", 170f, width = 20f, height = 20f)
            PDRadioButton(form).at("pay", 140f, 110f, width = 20f, height = 20f)
            // Two fields of one name are one field.
            PDTextField(form).at("name", 60f)
            form.fields = fields
            doc.save(out)
        }
    }

    private fun fields(file: File): Map<String, FormField> = runBlocking { PdfTools.formFields(file) }.associateBy { it.name }

    private fun shownText(file: File): String {
        val shown = File(dir, "shown-" + file.name)
        assertTrue("there is something to show", PdfLook.forViewing(file, shown))
        return PDDocument.load(shown).use { doc ->
            assertEquals("fields are part of the page", 0, doc.getPage(0).annotations.count { it.subtype == "Widget" })
            PDFTextStripper().getText(doc)
        }
    }

    private fun picture(file: File, scale: Float = 1f): Bitmap = PDDocument.load(file).use { PDFRenderer(it).renderImage(0, scale) }

    private fun Bitmap.dark(left: Int, top: Int, right: Int, bottom: Int): Int =
        (top until bottom).sumOf { y -> (left until right).count { x -> getPixel(x, y).let { Color.red(it) + Color.green(it) + Color.blue(it) < 300 } } }

    @Test
    fun theFieldsOfAFormAreListedOnceWithTheirChoices() {
        val f = fields(form(file("list.pdf")))
        assertEquals(listOf("name", "notes", "code", "secret", "country", "languages", "agree", "pay"), f.keys.toList())
        assertTrue(f.getValue("notes").multiline)
        assertEquals(5, f.getValue("code").maxLength)
        assertTrue(f.getValue("secret").password)
        assertEquals("what is seen, not what the file keeps", listOf(FieldChoice("TR", "Türkiye"), FieldChoice("DE", "Almanya")), f.getValue("country").options)
        assertTrue(f.getValue("languages").several)
        assertEquals(FieldType.CHECKBOX, f.getValue("agree").type)
        assertEquals("false", f.getValue("agree").value)
    }

    @Test
    fun whatIsFilledInIsKeptAndSeenOnThePage() = runBlocking {
        val file = form(file("filled.pdf"))
        PdfTools.fillForm(
            file,
            mapOf(
                "name" to "Şükrü Ağaoğlu", "notes" to "İlk satır\nikinci satır ığdır", "code" to "1234567", "secret" to "gizli",
                "country" to "TR", "languages" to "Türkçe\nDeutsch", "agree" to "true",
            ),
            flatten = false,
        )
        val f = fields(file)
        assertEquals("Şükrü Ağaoğlu", f.getValue("name").value)
        assertEquals("İlk satır\nikinci satır ığdır", f.getValue("notes").value)
        assertEquals("no more than the field takes", "12345", f.getValue("code").value)
        assertEquals("gizli", f.getValue("secret").value)
        assertEquals("TR", f.getValue("country").value)
        assertEquals("Türkçe\nDeutsch", f.getValue("languages").value)
        assertEquals("true", f.getValue("agree").value)
        val text = shownText(file)
        for (seen in listOf("Şükrü Ağaoğlu", "İlk satır", "ikinci satır ığdır", "12345", "Türkiye", "Deutsch")) assertTrue("$seen in: $text", text.contains(seen))
        assertEquals("both boxes of the field", 2, Regex("Şükrü Ağaoğlu").findAll(text).count())
        assertFalse("a password is not shown", text.contains("gizli"))
        assertTrue(text.contains("*****"))
        // Other apps go on with the font the form named.
        PDDocument.load(file).use { doc ->
            val d = doc.documentCatalog.getAcroForm(null).getField("name") as PDTextField
            assertEquals("/Helv 12 Tf 0 g", d.defaultAppearance)
            val look = d.widgets[0].normalAppearanceStream
            val font = look.resources.fontNames.map { look.resources.getFont(it) }.first { it.isEmbedded }
            assertTrue("only the letters that are used: ${font.name}", font.name.contains("+"))
        }
        assertTrue("the box is ticked", picture(File(dir, "shown-filled.pdf")).dark(42, 312, 58, 328) > 15)
    }

    @Test
    fun lettersThatHaveToBeShapedAreDrawn() = runBlocking {
        val file = form(file("arabic.pdf"))
        PdfTools.fillForm(file, mapOf("name" to "مرحبا بالعالم", "notes" to "नमस्ते दुनिया"), flatten = false)
        assertEquals("مرحبا بالعالم", fields(file).getValue("name").value)
        shownText(file)
        // The letters are thin, so they are looked at three times as large.
        val seen = picture(File(dir, "shown-arabic.pdf"), 3f)
        assertTrue("name", seen.dark(42 * 3, 38 * 3, 238 * 3, 58 * 3) > 300)
        assertTrue("notes", seen.dark(42 * 3, 82 * 3, 238 * 3, 138 * 3) > 300)
        // Filled in again with other letters, the drawing goes.
        PdfTools.fillForm(file, mapOf("name" to ""), flatten = false)
        shownText(file)
        assertEquals("empty again", 0, picture(File(dir, "shown-arabic.pdf"), 3f).dark(44 * 3, 40 * 3, 236 * 3, 56 * 3))
    }

    @Test
    fun radioButtonsWithoutNamesCanBeChosenAndTakenBack() = runBlocking {
        val file = form(file("radio.pdf"))
        // The looks of the buttons say what they stand for; without any there is nothing to choose from yet.
        PDDocument.load(file).use { doc ->
            val f = doc.documentCatalog.getAcroForm(null).getField("pay") as PDRadioButton
            f.widgets.forEachIndexed { i, w ->
                w.cosObject.setItem(COSName.AP, COSDictionary().apply {
                    setItem(COSName.N, COSDictionary().apply {
                        for (state in listOf("Off", listOf("Card", "Cash")[i])) setItem(name(state), doc.document.createCOSStream().apply { setItem(COSName.BBOX, PDRectangle(20f, 20f)); createOutputStream().use { it.write(if (state == "Off") byteArrayOf() else "2 2 16 16 re f".toByteArray()) } })
                    })
                })
                w.cosObject.setName(COSName.AS, "Off")
            }
            doc.save(file)
        }
        assertEquals(listOf(FieldChoice("Card"), FieldChoice("Cash")), fields(file).getValue("pay").options)
        assertEquals("", fields(file).getValue("pay").value)
        PdfTools.fillForm(file, mapOf("pay" to "Cash"), flatten = false)
        assertEquals("Cash", fields(file).getValue("pay").value)
        shownText(file)
        val seen = picture(File(dir, "shown-radio.pdf"))
        assertTrue("the second one", seen.dark(40, 370, 60, 390) > 200 && seen.dark(44, 344, 56, 356) == 0)
        PdfTools.fillForm(file, mapOf("pay" to ""), flatten = false)
        assertEquals("", fields(file).getValue("pay").value)
    }

    @Test
    fun aFormBecomesPlainContentWithAllItsValues() = runBlocking {
        val file = form(file("flat.pdf"))
        PdfTools.fillForm(file, mapOf("name" to "Işıl", "country" to "DE"), flatten = true)
        PDDocument.load(file).use { doc ->
            assertNull(doc.documentCatalog.getAcroForm(null))
            assertEquals(0, doc.getPage(0).annotations.size)
            val text = PDFTextStripper().getText(doc)
            assertTrue(text, text.contains("Işıl") && text.contains("Almanya"))
        }
    }

    @Test
    fun aFormThatLeavesItsLooksToTheViewerIsShown() {
        val file = form(file("needs.pdf"))
        PDDocument.load(file).use { doc ->
            val form = doc.documentCatalog.getAcroForm(null)
            form.cosObject.setBoolean(COSName.NEED_APPEARANCES, true)
            (form.getField("name") as PDTextField).cosObject.setString(COSName.V, "Çağrı")
            (form.getField("agree") as PDCheckBox).cosObject.setName(COSName.V, "Yes")
            form.getField("code").cosObject.setString(COSName.V, "42")
            doc.save(file)
        }
        assertEquals("true", fields(file).getValue("agree").value)
        val text = shownText(file)
        assertTrue(text, text.contains("Çağrı") && text.contains("42"))
        assertTrue("ticked", picture(File(dir, "shown-needs.pdf")).dark(42, 312, 58, 328) > 15)
    }

    // --- what other apps put on pages ------------------------------------------------------------------------

    /** A stamp of another app, whose look is turned and sits off the origin. */
    private fun foreignStamp(doc: PDDocument, page: PDPage) {
        val look = doc.document.createCOSStream().apply {
            setItem(COSName.BBOX, COSArray().apply { listOf(10f, 10f, 30f, 110f).forEach { add(com.tom_roush.pdfbox.cos.COSFloat(it)) } })
            setItem(COSName.MATRIX, COSArray().apply { listOf(0f, 1f, -1f, 0f, 0f, 0f).forEach { add(com.tom_roush.pdfbox.cos.COSFloat(it)) } })
            createOutputStream().use { it.write("0 0 0 rg 10 10 20 50 re f".toByteArray()) }
        }
        val a = COSDictionary().apply {
            setItem(COSName.SUBTYPE, name("Stamp"))
            setItem(COSName.RECT, PDRectangle(100f, 100f, 200f, 40f))
            setItem(COSName.AP, COSDictionary().apply { setItem(COSName.N, look) })
            setItem(COSName.CONTENTS, COSString("A stamp"))
            setItem(name("CA"), com.tom_roush.pdfbox.cos.COSFloat(0.5f))
        }
        val list = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: COSArray().also { page.cosObject.setItem(COSName.ANNOTS, it) }
        list.add(a)
    }

    @Test
    fun stampsOfOtherAppsLookAsTheyWereMade() = runBlocking {
        val file = file("stamp.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle(400f, 300f)))
            foreignStamp(doc, doc.getPage(0))
            PdfMarks.addStamp(doc, 0, PagePoint(0.5f, 0.2f), 0.3f, StampSpec(StampKind.APPROVED, "APPROVED"))
            PdfMarks.addMarkup(doc, 0, MarkupKind.HIGHLIGHT, listOf(PageBox(0.1f, 0.85f, 0.4f, 0.95f)), 0xFFE066, "")
            doc.save(file)
        }
        assertEquals("only the other app's stamp is part of the page", listOf(true, false, false), PdfTools.annotations(file).map { it.inPage })
        val shown = File(dir, "shown-stamp.pdf")
        assertTrue(PdfLook.forViewing(file, shown))
        PDDocument.load(shown).use { doc ->
            assertEquals("ours stay on top of the page", listOf("Stamp", "Highlight"), doc.getPage(0).annotations.map { it.subtype })
        }
        // Turned by a quarter, the bar fills the right half of the stamp's place, and is not made pale.
        val seen = picture(shown)
        assertTrue("right half", seen.dark(205, 165, 295, 195) > 90 * 30 * 0.95)
        assertEquals("left half", 0, seen.dark(105, 165, 195, 195))
        assertEquals("the file itself stays", 3, PdfTools.annotations(file).size)
    }

    @Test
    fun picturesOfPagesShowEverythingOnThem() = runBlocking {
        val file = file("pictures.pdf")
        PDDocument().use { doc ->
            repeat(2) { doc.addPage(PDPage(PDRectangle(400f, 300f))) }
            PdfMarks.addInk(doc, 0, listOf(listOf(PagePoint(0.1f, 0.5f), PagePoint(0.9f, 0.5f))), InkStyle(0, 10f))
            PdfMarks.addInk(doc, 1, listOf(listOf(PagePoint(0.1f, 0.5f), PagePoint(0.9f, 0.5f))), InkStyle(0, 10f))
            // Without a look of its own.
            doc.getPage(0).annotations.first().cosObject.removeItem(COSName.AP)
            doc.save(file)
        }
        val flat = File(dir, "pictures-flat.pdf")
        assertTrue(PdfLook.forPictures(file, flat, listOf(0)))
        PDDocument.load(flat).use { doc -> assertEquals("only the pages asked for", listOf(0, 1), doc.pages.map { it.annotations.size }) }
        assertTrue(picture(flat).dark(50, 140, 350, 160) > 300 * 8)
        PdfOps.flatten(file, flat)
        PDDocument.load(flat).use { doc -> assertEquals(listOf(0, 0), doc.pages.map { it.annotations.size }) }
    }
}
