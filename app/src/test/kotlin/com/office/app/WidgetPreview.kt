package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.compose
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.widget.InkwellWidget
import com.office.core.FileKind
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The home-screen widget, rendered to app/build/screens/ with recent files and with the app lock on. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-night-xxhdpi")
class WidgetPreview {

    @OptIn(ExperimentalGlanceApi::class)
    private fun render(name: String) {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        val views = runBlocking { InkwellWidget().compose(app, size = DpSize(320.dp, 190.dp)) }
        val parent = FrameLayout(app)
        val view = views.apply(app, parent)
        val d = app.resources.displayMetrics.density
        val w = (320 * d).toInt()
        val h = (190 * d).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply { drawColor(0xFF3A4660.toInt()); view.draw(this) }
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve(name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun widget() {
        val app = ApplicationProvider.getApplicationContext<OfficeApp>()
        runBlocking {
            listOf("Budget 2026.xlsx" to FileKind.SPREADSHEET, "Pitch deck.pptx" to FileKind.PRESENTATION, "Contract.pdf" to FileKind.PDF, "Meeting notes.docx" to FileKind.DOCUMENT)
                .forEach { (n, k) -> app.container.recents.record(FileInfo(Uri.parse("content://x/$n"), n, 1000, null, k)) }
        }
        render("dark_19_widget.png")
        app.container.lock.setPin("2468")
        render("dark_19_widget_locked.png")
        app.container.lock.disable()
    }
}
