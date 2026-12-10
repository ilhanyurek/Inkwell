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
import com.office.app.ui.privatefiles.PrivateFilesScreen
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Private files: listed behind the lock, opened in place, kept out of recent files, deleted for good. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class PrivateFilesPreview {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun listOpenAndDelete() {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        val c = app.container
        c.lock.setPin("2468")
        val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")
        File(fixtures, "budget.xlsx").copyTo(File(c.privateFiles.dir, "Salary 2026.xlsx"), overwrite = true)
        File(fixtures, "report.docx").copyTo(File(c.privateFiles.dir, "Medical report.docx"), overwrite = true)
        var opened: Uri? = null
        rule.setContent { OfficeTheme(ThemeMode.DARK) { PrivateFilesScreen(c, {}, { opened = it }) } }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("private_list")).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("dark_18_private.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }

        rule.onNodeWithTag("private_file_Medical report.docx").performClick()
        val uri = opened!!
        assertTrue(c.privateFiles.isPrivate(uri))
        assertFalse(c.privateFiles.isPrivate(Uri.fromFile(File(app.filesDir, "other.docx"))))
        runBlocking {
            c.recents.record(FileInfo(uri, "Medical report.docx", 1, null, FileKind.DOCUMENT))
            assertTrue(c.recents.files.first().none { it.uri == uri })
        }

        rule.onNodeWithTag("private_menu_Salary 2026.xlsx").performClick()
        rule.onNodeWithTag("private_delete").performClick()
        rule.onNodeWithTag("private_delete_confirm").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Medical report.docx"), c.privateFiles.dir.list()!!.toList())
        c.lock.disable()
    }
}
