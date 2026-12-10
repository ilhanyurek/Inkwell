package com.office.app

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.app.ui.book.BookReaderScreen
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The e-book reader on the sample book, written to app/build/screens/. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class BookPreview {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val out = File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }

    private fun shot(name: String) {
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        File(out, "$name.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun reader() {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        val file = File(app.cacheDir, "book.epub")
        file.writeBytes(File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures/book.epub").readBytes())
        val uri = Uri.fromFile(file)
        var theme by mutableStateOf(ThemeMode.DARK)
        rule.setContent { OfficeTheme(theme) { BookReaderScreen(app.container, uri, FileInfo(uri, "book.epub", file.length(), "application/epub+zip", FileKind.EBOOK), {}) } }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("book_text")).fetchSemanticsNodes().isNotEmpty() }
        shot("dark_14_book")
        theme = ThemeMode.LIGHT
        shot("light_14_book")
        rule.onNodeWithTag("book_display").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("book_color_SEPIA")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("book_color_SEPIA").performClick()
        shot("light_14_book_display")
    }
}
