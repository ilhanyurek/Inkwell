package com.office.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.tools.PdfOps
import com.office.app.ui.pdf.PageText
import com.office.app.ui.pdf.PdfText
import com.office.app.ui.pdf.PdfTools
import com.office.app.ui.tools.LockedFile
import com.office.app.ui.tools.Options
import com.office.app.ui.tools.Picked
import com.office.app.ui.tools.RunResult
import com.office.app.ui.tools.ToolError
import com.office.app.ui.tools.ToolId
import com.office.app.ui.tools.WorkingCopies
import com.office.app.ui.tools.millimetres
import com.office.app.ui.tools.runTool
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.atan2
import kotlin.math.roundToInt

/** What the tools make of PDFs: on turned pages, in every script, with passwords, and with pictures of all kinds. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [PdfBoxRenderer::class, PdfBoxRenderer.Page::class])
class PdfOpsTest {

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")

    /** Results stay here to be looked at. */
    private val dir = File(System.getProperty("user.dir"), "build/pdf").apply { mkdirs() }
    private val work = File(app.cacheDir, "tools/test").apply { deleteRecursively(); mkdirs() }

    @After
    fun tearDown() { work.deleteRecursively() }

    /** A PDF with a page for each of [rotations], 420 x 300 before it is turned, moved away from the corner of its space. */
    private fun pdf(name: String, rotations: List<Int> = listOf(0), draw: (PDDocument, PDPage, PDPageContentStream) -> Unit = { _, _, _ -> }): File =
        File(work, name).also { file ->
            PDDocument().use { doc ->
                for (r in rotations) {
                    val page = PDPage(PDRectangle(30f, 50f, 420f, 300f)).also { it.rotation = r }
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { draw(doc, page, it) }
                }
                doc.save(file)
            }
        }

    private fun PDPageContentStream.words(text: String, x: Float, y: Float) {
        beginText()
        setFont(PDType1Font.HELVETICA, 12f)
        newLineAtOffset(x, y)
        showText(text)
        endText()
    }

    private fun text(file: File, page: Int, password: String = ""): String =
        PDDocument.load(file, password).use { PageText().read(it, page - 1).trim() }

    /** The letters of [page] with their places on it as it is shown, in points from its top left corner, and their direction. */
    private fun letters(file: File, page: Int): List<Triple<String, Pair<Float, Float>, Int>> = PDDocument.load(file).use { doc ->
        val out = ArrayList<Triple<String, Pair<Float, Float>, Int>>()
        val p = doc.getPage(page - 1)
        object : PDFTextStripper() {
            override fun processTextPosition(t: TextPosition) {
                val m = t.textMatrix
                val box = p.cropBox
                val (x, y) = m.translateX to m.translateY
                val at = when (p.rotation) {
                    90 -> y to x
                    180 -> box.width - x to y
                    270 -> box.height - y to box.width - x
                    else -> x to box.height - y
                }
                val angle = Math.toDegrees(atan2(m.shearY.toDouble(), m.scaleX.toDouble())).roundToInt() - p.rotation
                out += Triple(t.unicode, at, (angle % 360 + 360) % 360)
            }
        }.apply { startPage = page; endPage = page }.getText(doc)
        out
    }

    private suspend fun run(tool: ToolId, files: List<Pair<File, String?>>, change: Options.() -> Unit = {}): RunResult {
        val copies = WorkingCopies(app.container.files, File(work, "copies-${System.nanoTime()}"))
        val picked = files.map { (f, password) -> Picked(Uri.fromFile(f), f.name, f.length()).also { if (password != null) copies.unlock(it, password) } }
        val pages = if (files[0].first.extension == "pdf") PdfOps.pageCount(copies.of(picked[0]).file) else 0
        return runTool(app, tool, picked, Options().apply(change), work, pages, copies) {}
    }

    private suspend fun made(tool: ToolId, file: File, password: String? = null, change: Options.() -> Unit = {}): List<File> =
        (run(tool, listOf(file to password), change) as RunResult.Files).output.files

    // --- writing on pages -----------------------------------------------------------------------

    @Test
    fun watermarksLieAcrossTheMiddleOfThePageAsItIsShown(): Unit = runBlocking {
        val source = pdf("turned.pdf", listOf(0, 90, 180, 270)) { _, _, cs -> cs.words("Body", 60f, 80f) }
        for (angle in listOf(0, 45, 90)) {
            val out = File(dir, "watermark_$angle.pdf")
            PdfOps.watermark(source, "DRAFT", 40f, 0.3f, angle.toFloat(), 0xC62828, out)
            for (page in 1..4) {
                val what = "page $page, $angle degrees"
                val signs = letters(out, page).filter { it.first in "DRAFT" }
                assertEquals(what, "DRAFT", signs.joinToString("") { it.first })
                assertTrue(what, signs.all { it.third == angle })
                val (w, h) = if (page % 2 == 1) 420f to 300f else 300f to 420f
                val (first, last) = signs.first().second to signs.last().second
                // The first and the last letter are about as far from the middle; letters are drawn from their left edge.
                assertEquals("$what: middle x", w / 2, (first.first + last.first) / 2, 26f)
                assertEquals("$what: middle y", h / 2, (first.second + last.second) / 2, 26f)
            }
        }
    }

    @Test
    fun watermarksKeepTheLettersOfAllScripts(): Unit = runBlocking {
        val source = pdf("plain.pdf")
        for ((name, words) in listOf("turkish" to "GİZLİ ığüşöç", "arabic" to "مسودة سرية", "hindi" to "गोपनीय मसौदा", "japanese" to "社外秘", "mixed" to "Черновик 草案 €")) {
            val out = File(dir, "watermark_$name.pdf")
            PdfOps.watermark(source, words, 40f, 0.5f, 0f, 0x2F5BC4, out)
            assertEquals(words.replace(" ", ""), text(out, 1).replace(Regex("\\s"), ""))
        }
    }

    @Test
    fun pageNumbersStandUprightWhereTheyWereWanted(): Unit = runBlocking {
        val source = pdf("numbers.pdf", listOf(0, 90, 180, 270))
        for (position in PdfOps.Position.entries) {
            val out = File(dir, "numbers_$position.pdf")
            PdfOps.pageNumbers(source, position, PdfOps.NumberFormat.PAGE_WORD, 5, 11f, "Sayfa", out)
            for (page in 1..4) {
                val what = "$position on page $page"
                assertEquals(what, "Sayfa ${page + 4}", text(out, page))
                val signs = letters(out, page)
                assertTrue(what, signs.all { it.third == 0 })
                val (w, h) = if (page % 2 == 1) 420f to 300f else 300f to 420f
                val (x, y) = signs.first().second
                val right = signs.last().second.first
                when {
                    "LEFT" in position.name -> assertEquals(what, 28f, x, 1f)
                    "RIGHT" in position.name -> assertEquals(what, w - 28f, right + 6f, 3f)
                    else -> assertEquals(what, w / 2, (x + right + 6f) / 2, 3f)
                }
                if ("TOP" in position.name) assertEquals(what, 39f, y, 1f) else assertEquals(what, h - 28f, y, 1f)
            }
        }
        val total = File(work, "total.pdf")
        PdfOps.pageNumbers(source, PdfOps.Position.BOTTOM_CENTER, PdfOps.NumberFormat.OF_TOTAL, 1, 11f, "", total)
        assertEquals(listOf("1 / 4", "4 / 4"), listOf(text(total, 1), text(total, 4)))
    }

    @Test
    fun marginsAreCutFromThePageAsItIsShown(): Unit = runBlocking {
        val source = pdf("crop.pdf", listOf(0, 90, 180, 270))
        val out = File(work, "cropped.pdf")
        PdfOps.crop(source, null, floatArrayOf(10f, 20f, 30f, 40f), out)
        PDDocument.load(out).use { doc ->
            fun box(page: Int) = doc.getPage(page).cropBox.let { listOf(it.lowerLeftX - 30, it.lowerLeftY - 50, 420 + 30 - it.upperRightX, 300 + 50 - it.upperRightY).map(Float::roundToInt) }
            // Left, bottom, right and top of the page before it is turned.
            assertEquals(listOf(10, 40, 30, 20), box(0))
            assertEquals(listOf(20, 10, 40, 30), box(1))
            assertEquals(listOf(30, 20, 10, 40), box(2))
            assertEquals(listOf(40, 30, 20, 10), box(3))
        }
        PdfOps.crop(source, setOf(1), floatArrayOf(10f, 20f, 30f, 40f), out)
        PDDocument.load(out).use { doc -> assertEquals(listOf(420f, 360f - 0f), listOf(doc.getPage(0).cropBox.width, doc.getPage(1).cropBox.width)) }
        assertTrue(runCatching { PdfOps.crop(source, null, floatArrayOf(200f, 0f, 215f, 0f), out) }.exceptionOrNull() is PdfOps.NothingLeft)
        val error = runCatching { made(ToolId.CROP, source) { for (i in 0..3) cropMm[i] = "70" } }.exceptionOrNull()
        assertEquals(R.string.tool_crop_nothing_left, (error as? ToolError)?.message0)
    }

    @Test
    fun lengthsAreReadAsTheyAreTypedEverywhere() {
        assertEquals(12.5f, millimetres("12.5"))
        assertEquals(12.5f, millimetres("12,5"))
        assertEquals(12.5f, millimetres("١٢٫٥"))
        assertEquals(12f, millimetres("१२"))
        assertEquals(0f, millimetres(" "))
        assertNull(millimetres("1.2.3"))
        assertNull(millimetres(","))
    }

    // --- passwords --------------------------------------------------------------------------------

    @Test
    fun whatIsNotAllowedIsNotAllowedToWhoeverHasThePassword(): Unit = runBlocking {
        val source = pdf("secret.pdf") { _, _, cs -> cs.words("Body", 60f, 80f) }
        val out = File(work, "protected.pdf")
        PdfOps.protect(source, "çok gizli", allowPrint = true, allowCopy = false, allowEdit = false, out)
        PDDocument.load(out, "çok gizli").use { doc ->
            val may = doc.currentAccessPermission
            assertFalse(may.isOwnerPermission)
            assertTrue(may.canPrint())
            assertFalse(may.canExtractContent())
            assertFalse(may.canModify())
        }
        PdfOps.protect(source, "x", allowPrint = true, allowCopy = true, allowEdit = true, out)
        PDDocument.load(out, "x").use { assertTrue(it.currentAccessPermission.canModify()) }
        assertTrue(runCatching { PDDocument.load(out).close() }.exceptionOrNull() is InvalidPasswordException)
    }

    @Test
    fun whatIsMadeFromAProtectedFileIsProtectedToo(): Unit = runBlocking {
        val locked = File(work, "Rapor ğüş.pdf")
        PdfOps.protect(File(fixtures, "form.pdf"), "1234", allowPrint = true, allowCopy = false, allowEdit = true, locked)

        val without = runCatching { made(ToolId.ROTATE, locked) }.exceptionOrNull()
        assertTrue("$without", without is LockedFile && !without.wrong && without.picked.name == "Rapor ğüş.pdf")
        val wrong = runCatching { made(ToolId.ROTATE, locked, "4321") }.exceptionOrNull()
        assertTrue("$wrong", wrong is LockedFile && wrong.wrong)

        val parts = made(ToolId.SPLIT, locked, "1234") { splitEvery = true }
        assertEquals(listOf("Rapor ğüş-1.pdf", "Rapor ğüş-2.pdf"), parts.map { it.name })
        for ((tool, name) in listOf(ToolId.ROTATE to "rotated", ToolId.WATERMARK to "watermarked", ToolId.METADATA to null, ToolId.FLATTEN to "flattened")) {
            val file = made(tool, locked, "1234") { text = "TASLAK" }.single()
            assertEquals(if (name == null) "Rapor ğüş.pdf" else "Rapor ğüş-$name.pdf", file.name)
            assertTrue("$tool", runCatching { PDDocument.load(file).close() }.exceptionOrNull() is InvalidPasswordException)
            assertTrue("$tool", "Application form" in text(file, 1, "1234"))
            PDDocument.load(file, "1234").use { assertFalse("$tool", it.currentAccessPermission.canExtractContent()) }
            assertEquals("$tool leaves nothing else behind", 1, file.parentFile!!.list()!!.size)
        }

        val merged = run(ToolId.MERGE, listOf(locked to "1234", File(fixtures, "form.pdf") to null)) as RunResult.Files
        assertEquals(app.getString(R.string.tool_merge_no_password), merged.output.note)
        PDDocument.load(merged.output.files.single()).use { assertEquals(4, it.numberOfPages) }

        val open = made(ToolId.UNLOCK, locked, "1234") { password = "1234" }.single()
        PDDocument.load(open).use { assertFalse(it.isEncrypted) }
        // Another password in place of the old one.
        val changed = made(ToolId.PROTECT, locked, "1234") { password = "5678" }.single()
        assertTrue(runCatching { PDDocument.load(changed, "1234").close() }.exceptionOrNull() is InvalidPasswordException)
        PDDocument.load(changed, "5678").use { assertEquals(2, it.numberOfPages) }
    }

    @Test
    fun filesThatOnlyRestrictTheirReadersAreMergedWithoutAsking(): Unit = runBlocking {
        val restricted = File(work, "restricted.pdf")
        PDDocument.load(File(fixtures, "form.pdf")).use { doc ->
            doc.protect(StandardProtectionPolicy("owner", "", AccessPermission().apply { setCanPrint(false); setCanAssembleDocument(false) }).apply { encryptionKeyLength = 128 })
            doc.save(restricted)
        }
        val merged = run(ToolId.MERGE, listOf(File(fixtures, "form.pdf") to null, restricted to null)) as RunResult.Files
        PDDocument.load(merged.output.files.single()).use { assertEquals(4, it.numberOfPages); assertFalse(it.isEncrypted) }
        val rotated = made(ToolId.ROTATE, restricted).single()
        PDDocument.load(rotated).use { assertFalse("still not to be printed", it.currentAccessPermission.canPrint()) }
    }

    @Test
    fun damagedFilesAreNamed(): Unit = runBlocking {
        val broken = File(work, "broken.pdf").apply { writeText("%PDF-1.7\nnothing that belongs into a PDF") }
        val error = runCatching { made(ToolId.ROTATE, broken) }.exceptionOrNull() as? ToolError
        assertEquals(R.string.tool_file_unreadable, error?.message0)
        assertEquals("broken.pdf", error?.args?.single())
        val sheet = File(work, "broken.xls").apply { writeBytes(File(fixtures, "budget.xls").readBytes().copyOf(3000)) }
        assertEquals(R.string.error_cannot_read_sheet, (runCatching { made(ToolId.EXCEL_TO_PDF, sheet) }.exceptionOrNull() as? ToolError)?.message0)
        val missing = Uri.fromFile(File(work, "missing.pdf"))
        val copies = WorkingCopies(app.container.files, File(work, "none"))
        assertEquals(R.string.error_cannot_open, (runCatching { copies.of(Picked(missing, "missing.pdf", null)) }.exceptionOrNull() as? ToolError)?.message0)
        assertTrue("nothing is left of what failed", work.listFiles()!!.none { it.name.startsWith("out-") })
    }

    // --- pictures ---------------------------------------------------------------------------------

    private fun photo(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val r = java.util.Random(1)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = ((x * 255 / w + r.nextInt(24)) and 0xFF).let { g -> android.graphics.Color.rgb(g, g, g) }
            b.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    private fun pictures(file: File): Map<String, PDImageXObject> = HashMap<String, PDImageXObject>().also { all ->
        PDDocument.load(file).use { doc ->
            val res = doc.getPage(0).resources
            for (n in res.xObjectNames) (res.getXObject(n) as? PDImageXObject)?.let { all[n.name] = it }
        }
    }

    @Test
    fun onlyPlainPicturesAreMadeSmaller(): Unit = runBlocking {
        val source = pdf("pictures.pdf") { doc, _, cs ->
            // As other apps, and this one before, write it: with a mask that hides nothing.
            val big = JPEGFactory.createFromImage(doc, photo(2400, 1600), 0.98f)
            cs.drawImage(big, 40f, 60f, 200f, 133f)
            // The same data as a picture for printing, and as one with a mask: neither may change.
            val print = JPEGFactory.createFromImage(doc, photo(900, 600), 0.98f)
            print.cosObject.setItem(COSName.DECODE, COSArray().apply { repeat(3) { add(COSInteger.ONE); add(COSInteger.ZERO) } })
            cs.drawImage(print, 250f, 60f, 100f, 66f)
            val cut = LosslessFactory.createFromImage(doc, photo(300, 200).also { it.setPixel(5, 5, 0x40FF0000) })
            assertNotNull(cut.cosObject.getDictionaryObject(COSName.SMASK))
            cs.drawImage(cut, 250f, 160f, 100f, 66f)
        }
        val before = pictures(source)
        val out = File(dir, "compressed.pdf")
        assertTrue(PdfOps.compress(source, 1100, 0.5f, out))
        val after = pictures(out)
        assertEquals(before.keys.size, after.size)
        val sizes = { m: Map<String, PDImageXObject> -> m.values.map { it.width to it.height }.toSet() }
        assertEquals(setOf(1100 to 733, 900 to 600, 300 to 200), sizes(after))
        assertTrue(before.values.all { it.cosObject.containsKey(COSName.SMASK) })
        assertEquals("only what shows through is masked", setOf(900 to 600, 300 to 200), after.values.filter { it.cosObject.containsKey(COSName.SMASK) }.map { it.width to it.height }.toSet())
        // A file that cannot become smaller stays, and says so.
        assertFalse(PdfOps.compress(out, 1100, 0.98f, File(work, "again.pdf")))
        assertEquals(R.string.tool_compress_no_gain, (runCatching { made(ToolId.COMPRESS, out) { compressLevel = 0 } }.exceptionOrNull() as? ToolError)?.message0)
    }

    @Test
    fun photosComeOutAsTheyWerePutIn(): Unit = runBlocking {
        val original = java.io.ByteArrayOutputStream().also { photo(320, 200).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val source = pdf("photos.pdf") { doc, _, cs ->
            cs.drawImage(JPEGFactory.createFromStream(doc, original.inputStream()), 40f, 60f, 160f, 100f)
            cs.drawImage(LosslessFactory.createFromImage(doc, photo(64, 48)), 240f, 60f, 64f, 48f)
        }
        val files = made(ToolId.EXTRACT_IMAGES, source)
        assertEquals(setOf("jpg", "png"), files.map { it.extension }.toSet())
        assertTrue(files.all { it.name.startsWith("photos-image") })
        assertArrayEquals(original, files.single { it.extension == "jpg" }.readBytes())
        val png = BitmapFactory.decodeFile(files.single { it.extension == "png" }.path)
        assertEquals(64 to 48, png.width to png.height)
        assertEquals(R.string.tool_no_images, (runCatching { made(ToolId.EXTRACT_IMAGES, pdf("none.pdf")) }.exceptionOrNull() as? ToolError)?.message0)
    }

    @Test
    fun picturesOfPagesHaveTheSizeOfThePageAndNamesInOrder(): Unit = runBlocking {
        val source = pdf("pages.pdf", List(10) { if (it == 1) 90 else 0 }) { _, _, cs -> cs.words("Body", 60f, 80f) }
        val files = made(ToolId.PDF_TO_IMAGES, source) { dpi = 144; imageFormat = PdfOps.ImageFormat.PNG }
        assertEquals("pages-01.png", files.first().name)
        assertEquals("pages-10.png", files.last().name)
        fun size(f: File) = BitmapFactory.decodeFile(f.path).let { it.width to it.height }
        assertEquals(840 to 600, size(files[0]))
        assertEquals(600 to 840, size(files[1]))
        val slides = made(ToolId.PDF_TO_PPT, source).single()
        assertEquals("pages.pptx", slides.name)
        assertEquals("only the slides are left", listOf("pages.pptx"), slides.parentFile!!.list()!!.toList())
        val deck = slides.inputStream().use { com.office.core.pptx.PptxReader.read(it) }
        assertEquals(10, deck.slides.size)
        val single = run(ToolId.PDF_TO_IMAGES, listOf(pdf("one.pdf") to null)) as RunResult.Files
        assertEquals("one-1.jpg" to "image/jpeg", single.output.files.single().name to single.output.mime)
    }

    @Test
    fun anUnreadablePictureIsNamedAndNothingIsLeftOut(): Unit = runBlocking {
        val good = File(work, "good.png").apply { outputStream().use { photo(60, 40).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val bad = File(work, "holiday.jpg").apply { writeText("not a picture") }
        val error = runCatching { run(ToolId.IMAGES_TO_PDF, listOf(good to null, bad to null)) }.exceptionOrNull() as? ToolError
        assertEquals(R.string.tool_file_unreadable, error?.message0)
        assertEquals("holiday.jpg", error?.args?.single())
        val both = (run(ToolId.IMAGES_TO_PDF, listOf(good to null, good to null)) as RunResult.Files).output.files.single()
        assertEquals("good.pdf", both.name)
        PDDocument.load(both).use { assertEquals(2, it.numberOfPages) }
    }

    // --- text -------------------------------------------------------------------------------------

    @Test
    fun wordsStayWholeOnAPageThatLiesOnItsSide(): Unit = runBlocking {
        for (degrees in listOf(90, 180, 270)) {
            val turned = made(ToolId.ROTATE, File(fixtures, "form.pdf")) { this.degrees = degrees }.single()
            assertTrue("$degrees", "Application form (Inkwell fixture)" in made(ToolId.PDF_TO_TEXT, turned).single().readText().lines())
            assertTrue("$degrees", "Second page with searchable text: Ankara" in PdfTools.pageTexts(turned)[1].lines())
            assertEquals("$degrees", listOf("Application", "form", "(Inkwell", "fixture)"), PdfTools.words(turned, 0).take(4).map { it.text })
        }
        // Text that runs up the side of a page, beside a table of contents that is upright.
        val mixed = pdf("mixed.pdf", listOf(0, 90)) { _, page, cs ->
            cs.words("Upright words here", 60f, 80f)
            cs.beginText()
            cs.setFont(PDType1Font.HELVETICA, 12f)
            cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix.getRotateInstance(Math.PI / 2, 400f, 100f))
            cs.showText("Words up the side")
            cs.endText()
            assertNotNull(page)
        }
        for (page in 1..2) assertEquals(setOf("Upright words here", "Words up the side"), text(mixed, page).lines().filter { it.isNotBlank() }.toSet())
    }

    @Test
    fun turnedPagesReadLikeOthersInWord(): Unit = runBlocking {
        val source = File(fixtures, "form.pdf")
        val word = made(ToolId.PDF_TO_WORD, source).single()
        val doc = word.inputStream().use { com.office.core.docx.DocxReader.read(it) }
        assertTrue(doc.paragraphs.any { p -> "Ankara" in p.runs.joinToString("") { it.text } })
        val plain = made(ToolId.PDF_TO_TEXT, source).single()
        assertTrue("Ankara" in plain.readText())
        assertTrue(PDDocument.load(source).use { PdfText.blocks(it, 0) }.isNotEmpty())
        val lines = (run(ToolId.COMPARE, listOf(source to null, made(ToolId.WATERMARK, source) { text = "TASLAK"; angle = 0 }.single() to null)) as RunResult.Compare).lines
        assertEquals(listOf("TASLAK", "TASLAK"), lines.filter { it.kind != com.office.core.util.TextDiff.Kind.SAME }.map { it.text })
    }
}
