package com.office.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.ThemeMode
import com.office.app.ui.slides.SlideRenderer
import com.office.app.ui.templates.AppTemplateWords
import com.office.app.ui.templates.TemplatesScreen
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import com.office.core.pptx.PptxReader
import com.office.core.templates.TemplateKind
import com.office.core.templates.Templates
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File

/** The template gallery in both themes and the three slide themes as rendered, written to app/build/screens/. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class TemplatesPreview {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val out = File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }

    private fun save(bitmap: Bitmap, name: String) =
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun window(): Bitmap {
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        return bitmap!!
    }

    @Test
    fun gallery() {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        var theme by mutableStateOf(ThemeMode.DARK)
        rule.setContent { OfficeTheme(theme) { TemplatesScreen(app.container, {}, {}, {}) } }
        save(window(), "dark_13_templates")
        theme = ThemeMode.LIGHT
        save(window(), "light_13_templates")

        for (kind in TemplateKind.entries.filter { it.file == FileKind.PRESENTATION }) {
            val pres = PptxReader.read(ByteArrayInputStream(Templates.build(kind, AppTemplateWords(app.resources))))
            for (i in listOf(0, 2)) {
                val scale = 960f / pres.width
                val bitmap = Bitmap.createBitmap(960, (pres.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                SlideRenderer.draw(android.graphics.Canvas(bitmap), pres.slides[i], pres, scale)
                save(bitmap, "slides_${kind.name.lowercase()}_$i")
            }
        }
    }
}
