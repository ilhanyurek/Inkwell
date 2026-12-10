package com.office.app

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.app.ui.slides.PresentationScreen
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A PowerPoint 97-2003 file in the slide viewer, written to app/build/screens/. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class PptPreview {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun legacyDeck() {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        val src = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures/legacy.ppt")
        val file = File(app.cacheDir, "Legacy deck.ppt").also { src.copyTo(it, overwrite = true) }
        val uri = Uri.fromFile(file)
        rule.setContent {
            OfficeTheme(ThemeMode.DARK) {
                PresentationScreen(app.container, uri, FileInfo(uri, file.name, file.length(), "application/vnd.ms-powerpoint", FileKind.PRESENTATION), {})
            }
        }
        rule.waitUntil(15_000) { rule.onAllNodes(androidx.compose.ui.test.hasText("Legacy Deck")).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("dark_16_ppt.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        rule.onNode(androidx.compose.ui.test.hasText("Old PowerPoint format (.ppt). Saving creates a .pptx copy.")).assertExists()
    }
}
