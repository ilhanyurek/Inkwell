package com.office.app

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.app.ui.archive.ArchiveScreen
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The archive browser, written to app/build/screens/; opening a document hands over a copy of it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class ArchivePreview {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun browse() {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")
        val zip = File(app.cacheDir, "Project files.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            for (name in listOf("Reports/report.docx", "Reports/budget.xlsx", "Slides/deck.pptx", "form.pdf", "book.epub")) {
                z.putNextEntry(ZipEntry(name)); z.write(File(fixtures, name.substringAfterLast('/')).readBytes()); z.closeEntry()
            }
            z.putNextEntry(ZipEntry("photo.raw")); z.write(ByteArray(2048)); z.closeEntry()
        }
        val uri = Uri.fromFile(zip)
        var opened: Uri? = null
        rule.setContent {
            OfficeTheme(ThemeMode.DARK) {
                ArchiveScreen(app.container, uri, FileInfo(uri, zip.name, zip.length(), "application/zip", FileKind.ARCHIVE), {}, { opened = it })
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("archive_list")).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("dark_15_zip.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        rule.onNodeWithTag("archive_entry_Reports").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("archive_entry_report.docx")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("archive_entry_report.docx").performClick()
        // The copy is taken on a background thread and handed over on the main one.
        rule.waitUntil(10_000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); opened != null }
        assertEquals(File(fixtures, "report.docx").length(), File(opened!!.path!!).length())
    }
}
