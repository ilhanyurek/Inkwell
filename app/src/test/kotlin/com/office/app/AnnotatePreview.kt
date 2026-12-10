package com.office.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.ThemeMode
import com.office.app.ui.pdf.InkStyle
import com.office.app.ui.pdf.MarkLayer
import com.office.app.ui.pdf.MarkOptions
import com.office.app.ui.pdf.MarkOptionsBar
import com.office.app.ui.pdf.MarkReader
import com.office.app.ui.pdf.MarkTool
import com.office.app.ui.pdf.MarkupKind
import com.office.app.ui.pdf.PageBox
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PdfMarks
import com.office.app.ui.pdf.ShapeKind
import com.office.app.ui.pdf.StampKind
import com.office.app.ui.pdf.StampSpec
import com.office.app.ui.pdf.ToolRail
import com.office.app.ui.theme.OfficeTheme
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

/**
 * The annotate mode with every kind of mark on a real page, written to app/build/screens/. The marks on screen are
 * drawn by the app, not by the PDF renderer, so they are compared with how the saved file looks.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class AnnotatePreview {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val out = File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }
    private val showcase = File(System.getProperty("user.dir"), "src/androidTest/assets/showcase")

    private fun save(bitmap: Bitmap, name: String) =
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

    /** The window as drawn. */
    private fun window(): Bitmap {
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        return bitmap!!
    }

    private fun marked(doc: PDDocument) {
        PdfMarks.addMarkup(doc, 0, MarkupKind.HIGHLIGHT, listOf(PageBox(0.11f, 0.238f, 0.82f, 0.262f)), 0xFFE45C, "")
        PdfMarks.addMarkup(doc, 0, MarkupKind.UNDERLINE, listOf(PageBox(0.11f, 0.30f, 0.6f, 0.32f)), 0x2F56B8, "")
        PdfMarks.addMarkup(doc, 0, MarkupKind.SQUIGGLY, listOf(PageBox(0.11f, 0.34f, 0.5f, 0.36f)), 0xD93A2B, "")
        PdfMarks.addInk(
            doc, 0,
            listOf(listOf(PagePoint(0.62f, 0.60f), PagePoint(0.66f, 0.57f), PagePoint(0.71f, 0.62f), PagePoint(0.76f, 0.58f), PagePoint(0.82f, 0.61f))),
            InkStyle(0x2F56B8, 2f),
        )
        PdfMarks.addInk(doc, 0, listOf(listOf(PagePoint(0.12f, 0.45f), PagePoint(0.5f, 0.452f))), InkStyle(0x7EE0A1, 12f, marker = true))
        PdfMarks.addShape(doc, 0, ShapeKind.RECTANGLE, PagePoint(0.08f, 0.5f), PagePoint(0.55f, 0.58f), 0xD93A2B, 2f)
        PdfMarks.addShape(doc, 0, ShapeKind.ARROW, PagePoint(0.75f, 0.45f), PagePoint(0.58f, 0.53f), 0xD93A2B, 2f)
        PdfMarks.addTextBox(doc, 0, PagePoint(0.6f, 0.38f), "Check the fee", 12f, 0xD93A2B, boxed = true)
        PdfMarks.addStamp(doc, 0, PagePoint(0.72f, 0.12f), 0.36f, StampSpec(StampKind.APPROVED, "APPROVED", "10 Dec 2026"))
        PdfMarks.addStamp(doc, 0, PagePoint(0.9f, 0.6f), 0.07f, StampSpec(StampKind.CHECK, "✓"))
    }

    @Test
    fun annotateMode() {
        val bytes = File(showcase, "Service Agreement.pdf").readBytes()
        val (bare, pageW, pageH) = PDDocument.load(bytes).use { doc ->
            val box = doc.getPage(0).cropBox
            Triple(PDFRenderer(doc).renderImage(0, 3f), box.width, box.height)
        }
        val marked = PDDocument.load(bytes).use { doc ->
            marked(doc)
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        val marks = PDDocument.load(marked).use { MarkReader.read(it) }

        var theme by mutableStateOf(ThemeMode.DARK)
        rule.setContent {
            OfficeTheme(theme) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    Row(Modifier.weight(1f).padding(8.dp), verticalAlignment = Alignment.Top) {
                        Box(Modifier.weight(1f).aspectRatio(pageW / pageH).testTag("page")) {
                            Image(bare.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            MarkLayer(0, marks, pageW, emptyMap(), emptyList(), emptyList())
                        }
                        Spacer(Modifier.width(8.dp))
                        ToolRail(MarkTool.MARKER, {}, canUndo = true, canRedo = false, onUndo = {}, onRedo = {})
                    }
                    MarkOptionsBar(MarkTool.MARKER, MarkOptions(), {}, {}, {})
                }
            }
        }
        for (t in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) {
            theme = t
            val whole = window()
            save(whole, "${theme.name.lowercase()}_12_annotate")
            if (theme != ThemeMode.DARK) continue

            // The same page as the saved file shows it, at the size it has on screen.
            val b = rule.onNodeWithTag("page").fetchSemanticsNode().boundsInWindow
            val shown = Bitmap.createBitmap(whole, b.left.toInt(), b.top.toInt(), b.width.toInt(), b.height.toInt())
            val file = PDDocument.load(marked).use { doc ->
                Bitmap.createScaledBitmap(PDFRenderer(doc).renderImage(0, 3f), shown.width, shown.height, true)
            }
            save(shown, "marks_screen")
            save(file, "marks_file")
            for (a in marks) {
                val r = android.graphics.Rect(
                    (a.left * shown.width).toInt().coerceAtLeast(0),
                    (a.top * shown.height).toInt().coerceAtLeast(0),
                    (a.right * shown.width).toInt().coerceAtMost(shown.width - 1),
                    (a.bottom * shown.height).toInt().coerceAtMost(shown.height - 1),
                )
                var sum = 0L
                for (y in r.top..r.bottom) for (x in r.left..r.right) {
                    val p = shown.getPixel(x, y)
                    val q = file.getPixel(x, y)
                    sum += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))
                }
                val d = sum / (3f * (r.width() + 1) * (r.height() + 1))
                println("mark ${a.subtype} ${a.name ?: ""}: difference $d")
                assertTrue("${a.subtype} looks the same on screen and in the file (difference $d)", d < 25f)
            }
        }
    }
}
