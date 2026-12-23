package com.office.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.scan.ScanSession
import com.office.core.scan.ScanFilter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The scanner with photos of the camera app: taking one again, deleting pages, moving corners and saving. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class ScanScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val dir = File(app.cacheDir, "documents")
    private val folder get() = ScanSession.folder(app)
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp(): Unit = runBlocking {
        folder.deleteRecursively()
        dir.deleteRecursively()
        dir.mkdirs()
        StandInDocuments.start(dir)
        app.container.settings.setTourSeen(true)
        app.container.recents.files.first().forEach { app.container.recents.remove(it.uri) }
        app.container.tabs.tabs.toList().forEach { app.container.tabs.close(it.id) }
    }

    @After
    fun tearDown() {
        if (::scenario.isInitialized) scenario.close()
        folder.deleteRecursively()
    }

    /** A sheet of paper on a dark table; [mark] is the grey of a square on it, to tell the photos apart. */
    private fun photo(mark: Int, w: Int = 900, h: Int = 1200): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        c.drawColor(Color.rgb(50, 45, 40))
        c.drawRect(150f, 150f, w - 150f, h - 150f, Paint().apply { color = Color.rgb(245, 245, 245) })
        c.drawRect(300f, 300f, 500f, 500f, Paint().apply { color = Color.rgb(mark, mark, mark) })
    }

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun wait(tag: String) = rule.waitUntil(20_000) { rule.waitForIdle(); there(tag) }
    private fun click(tag: String) { wait(tag); rule.onNodeWithTag(tag).performClick(); rule.waitForIdle() }

    private fun open() {
        val scan = Intent(MainActivity.SHORTCUT_ACTION).setClassName(app, MainActivity::class.java.name).putExtra("target", "scan")
        scenario = ActivityScenario.launch(scan)
    }

    /** A scan with one page for each of [marks], as it is found when the scanner opens. */
    private fun scanned(vararg marks: Int) = runBlocking {
        val s = ScanSession(app, folder)
        for (m in marks) s.add(photo(m), detect = true, filter = ScanFilter.ORIGINAL)
    }

    /** The pages as they are kept, each by the grey of its mark. */
    private fun marks(): List<Int> = runBlocking {
        val s = ScanSession(app, folder)
        s.pages.map { p -> Color.red(s.source(p)!!.getPixel(400, 400)).let { grey -> listOf(20, 90, 160, 210).minBy { kotlin.math.abs(it - grey) } } }
    }

    private fun started(): Pair<Intent, Int> {
        var found: Pair<Intent, Int>? = null
        rule.waitUntil(20_000) {
            rule.waitForIdle()
            scenario.onActivity { a -> found = shadowOf(a).nextStartedActivityForResult?.let { it.intent to it.requestCode } }
            found != null
        }
        return found!!
    }

    private fun answer(request: Pair<Intent, Int>, ok: Boolean, data: Uri? = null) {
        scenario.onActivity { it.activityResultRegistry.dispatchResult(request.second, if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, data?.let { u -> Intent().setData(u) }) }
        rule.waitForIdle()
    }

    /** The camera app takes [picture], or is left without a photo. */
    private fun camera(picture: Bitmap?) {
        val request = started()
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, request.first.action)
        @Suppress("DEPRECATION")
        val out = request.first.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
        if (picture != null) File(app.cacheDir, "exports/${out.lastPathSegment}").outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        answer(request, picture != null)
    }

    private fun save(name: String): File {
        click("scan_save")
        click("scan_save_confirm")
        val request = started()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.first.action)
        val target = File(dir, name).apply { createNewFile() }
        answer(request, ok = true, StandInDocuments.document(name))
        return target
    }

    @Test
    fun aPageIsOnlyReplacedByANewPhoto() {
        scanned(20, 90, 160)
        open()
        click("scan_thumb_1")
        click("scan_crop")
        click("scan_retake")
        // The camera is left without a photo: the page is as it was.
        camera(null)
        assertEquals(listOf(20, 90, 160), marks())
        click("scan_retake")
        camera(photo(210))
        rule.waitUntil(20_000) { rule.waitForIdle(); !there("scan_busy") }
        // Its corners are shown, and it stands where the old one was.
        click("scan_corners_done")
        wait("scan_review")
        assertEquals(listOf(20, 210, 160), marks())
        assertEquals("the old photo is gone", 3, folder.listFiles { f -> f.extension == "jpg" }!!.size)
        rule.onAllNodes(hasText(app.getString(R.string.scan_page_of, 2, 3))).fetchSemanticsNodes().also { assertEquals(1, it.size) }
    }

    @Test
    fun aDeletedPageCanBeBroughtBack() {
        scanned(20, 90, 160)
        open()
        click("scan_thumb_1")
        click("scan_delete")
        assertEquals(listOf(20, 160), marks().also { wait("scan_undo") })
        // Reading the scan again tidied the photo away; delete another page and take that back.
        click("scan_thumb_0")
        rule.mainClock.advanceTimeBy(7000)
        rule.waitForIdle()
        assertFalse("the note goes by itself", there("scan_undo"))
        click("scan_delete")
        click("scan_undo")
        assertFalse(there("scan_undo"))
        assertEquals(listOf(20, 160), marks())
        // The last page as well.
        click("scan_thumb_1")
        click("scan_delete")
        click("scan_delete")
        wait("scan_start")
        click("scan_undo")
        wait("scan_review")
        assertEquals(listOf(20), marks())
    }

    @Test
    fun aCornerAtTheEdgeOfThePhotoIsEasyToTakeHoldOf() {
        scanned(20)
        open()
        click("scan_crop")
        click("scan_whole")
        // From the empty space beside the photo's top left corner towards its middle.
        rule.onNodeWithTag("scan_corner_canvas").performTouchInput {
            val f = minOf((width - 44.dp.toPx()) / 900f, (height - 28.dp.toPx()) / 1200f)
            val corner = Offset((width - 900 * f) / 2, (height - 1200 * f) / 2)
            down(corner - Offset(8.dp.toPx(), 8.dp.toPx()))
            // Out over the edge first: the corner stays on the photo and is there when the finger is back.
            repeat(3) { moveBy(Offset(-10.dp.toPx(), -10.dp.toPx())) }
            repeat(10) { moveBy(Offset(12.dp.toPx(), 12.dp.toPx())) }
            up()
        }
        click("scan_corners_done")
        wait("scan_review")
        val quad = ScanSession(app, folder).pages.single().quad
        assertTrue("top left at ${quad.topLeft}", quad.topLeft.x > 150 && quad.topLeft.y > 150)
        assertEquals(900f, quad.bottomRight.x)
        assertEquals(1200f, quad.bottomRight.y)
    }

    @Test
    fun savingWithoutTextRecognitionStillMakesThePdf() {
        scanned(20, 90)
        open()
        val file = save("scan.pdf")
        // There is no recognition engine on this machine; the pages are saved without their text.
        rule.waitUntil(30_000) { rule.waitForIdle(); file.length() > 0 && !there("scan_review") }
        PDDocument.load(file).use { assertEquals(2, it.numberOfPages) }
        assertNull("the scan is finished", folder.listFiles()?.firstOrNull())
    }

    @Test
    fun aScanIsKeptWhenItsPdfCannotBeMade() {
        scanned(20, 90)
        folder.listFiles { f -> f.extension == "jpg" }!!.maxBy { it.name }.writeText("not a photo")
        open()
        val file = save("scan.pdf")
        rule.waitUntil(30_000) { rule.waitForIdle(); !file.exists() }
        wait("scan_review")
        assertEquals(2, ScanSession(app, folder).pages.size)
    }

    @Test
    fun savingCanBeStopped() {
        scanned(20, 90, 160, 210, 20, 90, 160, 210, 20, 90)
        open()
        val file = save("scan.pdf")
        click("scan_stop")
        rule.waitUntil(30_000) { rule.waitForIdle(); !there("scan_busy") }
        assertFalse("the empty file is gone", file.exists())
        assertTrue(there("scan_review"))
        assertEquals(10, ScanSession(app, folder).pages.size)
    }

    @Test
    fun aPhotoThatCannotBeKeptIsNotAdded() = runBlocking {
        val picture = File(dir, "photo.jpg").apply { outputStream().use { photo(20).compress(Bitmap.CompressFormat.JPEG, 92, it) } }
        // Something is in the way of the folder, as when the storage is full.
        folder.writeText("x")
        val s = ScanSession(app, folder)
        assertNull(s.add(Uri.fromFile(picture), detect = true, filter = ScanFilter.AUTO))
        assertEquals(0, s.pages.size)
        folder.delete()
        assertEquals(1, s.add(Uri.fromFile(picture), detect = true, filter = ScanFilter.AUTO)?.let { s.pages.size })
    }
}
